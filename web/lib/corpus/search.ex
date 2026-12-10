defmodule Corpus.Search do
  @moduledoc """
  Full-text search across verses and study notes via a sibling SQLite FTS5
  database (`v1-search.db`), plus entity and original-language lexicon lookups
  against `v1.db`.

  Keeping FTS5 in a sibling file preserves `v1.db`'s versioned schema untouched
  while giving sub-millisecond Porter-stemmed phrase, boolean, and paraphrase
  fallback search.
  """

  alias Corpus.{Database, Scripture}
  alias Exqlite.Sqlite3

  @version "v1"
  @default_limit 15
  @max_limit 50

  @stopwords MapSet.new(~w(
    a about after all also am an and any are art as at be because been before
    being behold between both but by came can come could did do does doing done
    each even for from further had has hast hath have having he her here hers
    herself him himself his how i if in into is it its itself just like may me
    might more most must my myself nay no nor not now of off on once only or
    other our ours ourselves out over own said same shall shalt she should so
    some such than that the thee their theirs them themselves then there these
    they thine this those thou through thus thy to too under unto up upon us
    very was we were what when where which while who whom whose why will wilt
    with would ye yea yet you your yours yourself yourselves
  ))

  @doc "Path to the sibling FTS5 search database for a versioned database path."
  def index_path(db_path) do
    String.replace_suffix(db_path, ".db", "-search.db")
  end

  @doc """
  Builds the read-only FTS5 search index at `target_path` from `source_path`.

  Written to a temporary `.building` file first and renamed atomically so a
  partial index is never exposed.
  """
  def build(source_path, target_path) do
    building = target_path <> ".building"
    File.rm(building)

    {:ok, src} = Sqlite3.open(source_path, mode: :readonly)
    {:ok, dst} = Sqlite3.open(building)

    try do
      :ok = Sqlite3.execute(dst, schema_sql())
      :ok = Sqlite3.execute(dst, "begin")
      index_verses(src, dst)
      if has_table?(src, "summary"), do: index_notes(src, dst)
      :ok = Sqlite3.execute(dst, "insert into verse_fts(verse_fts) values('optimize')")
      :ok = Sqlite3.execute(dst, "insert into note_fts(note_fts) values('optimize')")
      :ok = Sqlite3.execute(dst, "commit")
    rescue
      error ->
        File.rm(building)
        reraise error, __STACKTRACE__
    after
      Sqlite3.close(src)
      Sqlite3.close(dst)
    end

    File.rename!(building, target_path)
    :ok
  end

  @doc """
  Searches scripture verses with a three-stage cascade: exact phrase, all
  terms, and relaxed paraphrase fallback (dropping stopwords and ranking by
  BM25).

  Options:
    * `:edition` - edition slug (e.g. `"kjv"`, `"book-of-mormon"`, `"wlc"`)
    * `:work` - work name or slug (e.g. `"Bible"`, `"Book of Mormon"`)
    * `:book` - book name or slug (e.g. `"Alma"`, `"1-nephi"`)
    * `:include_originals` - include Hebrew/Greek editions when no `:edition` is given
    * `:exact` - require exact phrase match only (no relaxation)
    * `:limit` - max results (default #{@default_limit}, max #{@max_limit})
  """
  def verses(query, opts \\ []) when is_binary(query) do
    case search_pool() do
      nil ->
        {:error, :unavailable}

      pool ->
        cleaned = normalize_query(query)
        tokens = tokenize(cleaned)
        limit = clamp_limit(opts[:limit])

        if tokens == [] do
          {:ok, %{query: query, match_mode: "none", total_shown: 0, results: []}}
        else
          {mode, rows} = run_verse_cascade(pool, tokens, opts, limit)
          {:ok, %{query: query, match_mode: mode, total_shown: length(rows), results: rows}}
        end
    end
  end

  @doc "Searches chapter, book, and passage study notes (`summary` table)."
  def notes(query, opts \\ []) when is_binary(query) do
    case search_pool() do
      nil ->
        {:error, :unavailable}

      pool ->
        tokens = query |> normalize_query() |> tokenize()
        limit = clamp_limit(opts[:limit])

        if tokens == [] do
          {:ok, %{query: query, match_mode: "none", total_shown: 0, results: []}}
        else
          {mode, rows} = run_note_cascade(pool, tokens, opts, limit)
          {:ok, %{query: query, match_mode: mode, total_shown: length(rows), results: rows}}
        end
    end
  end

  @doc "Searches entities (people, places, groups, and alternate names/titles)."
  def entities(query, opts \\ []) when is_binary(query) do
    case Database.get(@version) do
      nil ->
        {:error, :unavailable}

      %{pool: pool} ->
        term = String.trim(query)
        limit = clamp_limit(opts[:limit])

        if term == "" do
          {:ok, %{query: query, total_shown: 0, results: []}}
        else
          like = "%#{escape_like(term)}%"
          exact = String.downcase(term)
          type_filter = opts[:type] && String.trim(opts[:type])

          {type_clause, params} =
            if type_filter && type_filter != "" do
              {" and lower(et.name) = lower(?4)", [like, exact, limit, type_filter]}
            else
              {"", [like, exact, limit]}
            end

          %{columns: columns, rows: rows} =
            Exqlite.query!(
              pool,
              """
              select e.id, e.name, et.name as type, e.description, e.latitude, e.longitude,
                     (select group_concat(en2.name, ', ')
                      from entity_name en2
                      where en2.entity_id = e.id and lower(en2.name) != lower(e.name)) as other_names,
                     (select count(*) from mention m where m.entity_id = e.id) as mention_count
              from entity e
              join entity_type et on et.id = e.entity_type_id
              where (
                e.name like ?1 escape '\\'
                or e.description like ?1 escape '\\'
                or exists (
                  select 1 from entity_name en
                  where en.entity_id = e.id and en.name like ?1 escape '\\'
                )
              )#{type_clause}
              order by
                case
                  when lower(e.name) = ?2 then 0
                  when exists (select 1 from entity_name en where en.entity_id = e.id and lower(en.name) = ?2) then 1
                  when lower(e.name) like (?2 || '%') then 2
                  else 3
                end,
                mention_count desc,
                e.name asc
              limit ?3
              """,
              params
            )

          results =
            rows
            |> rows_to_maps(columns)
            |> Enum.map(fn row ->
              other =
                case row.other_names do
                  nil -> []
                  str -> str |> String.split(", ") |> Enum.uniq()
                end

              %{
                id: row.id,
                name: row.name,
                type: row.type,
                description: row.description,
                other_names: other,
                mention_count: row.mention_count,
                coordinates:
                  if(row.latitude && row.longitude,
                    do: %{latitude: row.latitude, longitude: row.longitude}
                  )
              }
            end)

          {:ok, %{query: query, total_shown: length(results), results: results}}
        end
    end
  end

  @doc """
  Searches Hebrew and Greek headwords by Strong's number (e.g. `H7225`,
  `G3056`), original script (e.g. `λόγος`, `רֵאשִׁית`), or English gloss.
  Returns each headword with KJV renderings and sample verses.
  """
  def original_words(query, opts \\ []) when is_binary(query) do
    case Database.get(@version) do
      nil ->
        {:error, :unavailable}

      %{pool: pool} ->
        term = String.trim(query)
        limit = clamp_limit(opts[:limit], 10)

        if term == "" do
          {:ok, %{query: query, total_shown: 0, results: []}}
        else
          like = "%#{escape_like(term)}%"
          exact = String.upcase(term)
          lang_filter = normalize_language_filter(opts[:language])

          {lang_clause, params} =
            if lang_filter do
              {" and lg.iso_code = ?4", [like, exact, limit, lang_filter]}
            else
              {"", [like, exact, limit]}
            end

          %{columns: columns, rows: rows} =
            Exqlite.query!(
              pool,
              """
              select h.id, h.text, h.strongs, h.gloss, lg.name as language, lg.iso_code,
                     (select count(*) from word w where w.headword_id = h.id) as occurrences
              from headword h
              join language lg on lg.id = h.language_id
              where lg.iso_code <> 'en'
                and (
                  upper(coalesce(h.strongs, '')) = ?2
                  or upper(coalesce(h.strongs, '')) like ?1 escape '\\'
                  or h.text like ?1 escape '\\'
                  or coalesce(h.gloss, '') like ?1 escape '\\'
                )#{lang_clause}
              order by
                case
                  when upper(coalesce(h.strongs, '')) = ?2 then 0
                  when lower(coalesce(h.gloss, '')) = lower(?2) then 1
                  else 2
                end,
                occurrences desc,
                h.id asc
              limit ?3
              """,
              params
            )

          results =
            rows
            |> rows_to_maps(columns)
            |> Enum.map(fn hw ->
              %{
                id: hw.id,
                text: hw.text,
                strongs: hw.strongs,
                gloss: hw.gloss,
                language: hw.language,
                iso_code: hw.iso_code,
                occurrences: hw.occurrences,
                kjv_renderings: headword_renderings(pool, hw.id),
                sample_verses: headword_sample_verses(pool, hw.id, 6)
              }
            end)

          {:ok, %{query: query, total_shown: length(results), results: results}}
        end
    end
  end

  ## Verse FTS cascade

  defp run_verse_cascade(pool, tokens, opts, limit) do
    exact_only? = opts[:exact] == true

    cond do
      exact_only? ->
        rows = query_verses_fts(pool, phrase_expr(tokens), opts, limit)
        {"exact_phrase", rows}

      length(tokens) >= 2 ->
        phrase_rows = query_verses_fts(pool, phrase_expr(tokens), opts, limit)

        if phrase_rows != [] do
          {"exact_phrase", phrase_rows}
        else
          and_rows = query_verses_fts(pool, and_expr(tokens), opts, limit)

          if and_rows != [] do
            {"all_words", and_rows}
          else
            fallback_verse_search(pool, tokens, opts, limit)
          end
        end

      true ->
        rows = query_verses_fts(pool, and_expr(tokens), opts, limit)
        {"all_words", rows}
    end
  end

  defp fallback_verse_search(pool, tokens, opts, limit) do
    content = content_tokens(tokens)

    cond do
      content == [] ->
        {"relaxed_paraphrase", []}

      length(content) == 1 ->
        {"relaxed_paraphrase", query_verses_fts(pool, and_expr(content), opts, limit)}

      true ->
        # Try all content words (drops KJV/English filler stopwords first)
        strict_content = query_verses_fts(pool, and_expr(content), opts, limit)

        if strict_content != [] do
          {"relaxed_paraphrase", strict_content}
        else
          # Broad OR ranked by BM25, keeping hits that match a meaningful share of terms
          candidates = query_verses_fts(pool, or_expr(content), opts, min(limit * 3, 100))
          min_hits = min_overlap(length(content))

          ranked =
            candidates
            |> Enum.map(fn row -> {overlap_score(row.text, content), row} end)
            |> Enum.filter(fn {hits, _row} -> hits >= min_hits end)
            |> Enum.sort_by(fn {hits, _row} -> -hits end)
            |> Enum.take(limit)
            |> Enum.map(&elem(&1, 1))

          {"relaxed_paraphrase", ranked}
        end
    end
  end

  defp query_verses_fts(pool, match_expr, opts, limit) do
    {filters_sql, filter_params} = verse_filters(opts)

    sql = """
    select d.verse_id, d.edition_slug, d.edition_name, d.language, d.work,
           d.book_slug, d.book_name, d.chapter, d.verse, d.text
    from verse_fts
    join verse_doc d on d.verse_id = verse_fts.rowid
    where verse_fts match ?1#{filters_sql}
    order by bm25(verse_fts), d.edition_id, d.book_id, d.chapter, d.verse
    limit ?#{length(filter_params) + 2}
    """

    case Exqlite.query(pool, sql, [match_expr | filter_params] ++ [limit]) do
      {:ok, %{columns: columns, rows: rows}} ->
        rows
        |> rows_to_maps(columns)
        |> Enum.map(&format_verse_hit/1)

      {:error, _} ->
        []
    end
  end

  defp verse_filters(opts) do
    clauses = []
    params = []

    {clauses, params} =
      case non_empty(opts[:edition]) do
        nil ->
          if opts[:include_originals] == true do
            {clauses, params}
          else
            {clauses ++ [" and d.language = 'en'"], params}
          end

        edition ->
          idx = length(params) + 2
          {clauses ++ [" and lower(d.edition_slug) = lower(?#{idx})"], params ++ [edition]}
      end

    {clauses, params} =
      case non_empty(opts[:work]) do
        nil ->
          {clauses, params}

        work ->
          idx = length(params) + 2
          {clauses ++ [" and lower(d.work) = lower(?#{idx})"], params ++ [work]}
      end

    {clauses, params} =
      case non_empty(opts[:book]) do
        nil ->
          {clauses, params}

        book ->
          idx = length(params) + 2

          {clauses ++
             [" and (lower(d.book_slug) = lower(?#{idx}) or lower(d.book_name) = lower(?#{idx}))"],
           params ++ [book]}
      end

    {Enum.join(clauses), params}
  end

  defp format_verse_hit(row) do
    location = %{
      edition: row.edition_slug,
      book: row.book_slug,
      book_name: row.book_name,
      chapter: row.chapter,
      verse: row.verse
    }

    %{
      verse_id: row.verse_id,
      reference: Scripture.reference(location),
      edition: row.edition_slug,
      edition_name: row.edition_name,
      work: row.work,
      book: row.book_name,
      chapter: row.chapter,
      verse: row.verse,
      text: row.text,
      reader_path: reader_path(location)
    }
  end

  ## Note FTS cascade

  defp run_note_cascade(pool, tokens, opts, limit) do
    and_rows = query_notes_fts(pool, and_expr(tokens), opts, limit)

    if and_rows != [] do
      {"all_words", and_rows}
    else
      content = content_tokens(tokens)

      case content do
        [] ->
          {"relaxed_paraphrase", []}

        words ->
          rows = query_notes_fts(pool, or_expr(words), opts, limit)
          {"relaxed_paraphrase", rows}
      end
    end
  end

  defp query_notes_fts(pool, match_expr, opts, limit) do
    {kind_clause, params} =
      case non_empty(opts[:kind]) do
        nil -> {"", [match_expr, limit]}
        kind -> {" and lower(d.kind) = lower(?3)", [match_expr, limit, kind]}
      end

    sql = """
    select d.summary_id, d.kind, d.scope, d.reference, d.edition_slug, d.book_slug, d.chapter, d.text
    from note_fts
    join note_doc d on d.summary_id = note_fts.rowid
    where note_fts match ?1#{kind_clause}
    order by bm25(note_fts), d.summary_id
    limit ?2
    """

    case Exqlite.query(pool, sql, params) do
      {:ok, %{columns: columns, rows: rows}} ->
        rows
        |> rows_to_maps(columns)
        |> Enum.map(fn row ->
          %{
            id: row.summary_id,
            kind: row.kind,
            scope: row.scope,
            reference: row.reference,
            text: row.text
          }
        end)

      {:error, _} ->
        []
    end
  end

  ## Original words helpers

  defp headword_renderings(pool, headword_id) do
    %{columns: columns, rows: rows} =
      Exqlite.query!(
        pool,
        """
        select lower(k.text) as english, count(*) as uses
        from word o
        join word_match m on m.other_word_id = o.id
        join word k on k.id = m.word_id
        where o.headword_id = ?1
        group by lower(k.text)
        order by uses desc, english asc
        limit 12
        """,
        [headword_id]
      )

    rows_to_maps(rows, columns)
  end

  defp headword_sample_verses(pool, headword_id, limit) do
    %{columns: columns, rows: rows} =
      Exqlite.query!(
        pool,
        """
        select distinct v.id as verse_id, b.name as book_name, c.number as chapter, v.number as verse,
               e.name as edition_name, w.text as form
        from word w
        join verse v on v.id = w.verse_id
        join chapter c on c.id = v.chapter_id
        join book b on b.id = c.book_id
        join edition e on e.id = c.edition_id
        where w.headword_id = ?1
        order by w.sequence
        limit ?2
        """,
        [headword_id, limit]
      )

    rows
    |> rows_to_maps(columns)
    |> Enum.map(fn row ->
      %{
        verse_id: row.verse_id,
        reference:
          if(row.verse,
            do: "#{row.book_name} #{row.chapter}:#{row.verse}",
            else: "#{row.book_name} #{row.chapter}"
          ),
        edition: Scripture.edition_slug(row.edition_name),
        form: row.form
      }
    end)
  end

  ## Indexing pipeline

  defp schema_sql do
    """
    create table verse_doc (
      verse_id integer primary key,
      edition_id integer not null,
      edition_slug text not null,
      edition_name text not null,
      language text not null,
      work text not null,
      book_id integer not null,
      book_slug text not null,
      book_name text not null,
      chapter integer not null,
      verse integer,
      text text not null
    ) strict;

    create virtual table verse_fts using fts5(
      text,
      content='verse_doc',
      content_rowid='verse_id',
      tokenize='porter unicode61 remove_diacritics 2'
    );

    create table note_doc (
      summary_id integer primary key,
      kind text not null,
      scope text not null,
      reference text not null,
      edition_slug text,
      book_slug text,
      chapter integer,
      text text not null
    ) strict;

    create virtual table note_fts using fts5(
      text,
      content='note_doc',
      content_rowid='summary_id',
      tokenize='porter unicode61 remove_diacritics 2'
    );
    """
  end

  defp index_verses(src, dst) do
    {:ok, read_stmt} =
      Sqlite3.prepare(
        src,
        """
        select v.id, e.id, e.name, lg.iso_code, wk.name, b.id, b.name, c.number, v.number,
               w.before, w.text, w.after
        from verse v
        join chapter c on c.id = v.chapter_id
        join edition e on e.id = c.edition_id
        join work wk on wk.id = e.work_id
        join language lg on lg.id = e.language_id
        join book b on b.id = c.book_id
        join word w on w.verse_id = v.id
        order by v.id, w.position
        """
      )

    {:ok, ins_doc} =
      Sqlite3.prepare(
        dst,
        """
        insert into verse_doc (
          verse_id, edition_id, edition_slug, edition_name, language, work,
          book_id, book_slug, book_name, chapter, verse, text
        ) values (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8, ?9, ?10, ?11, ?12)
        """
      )

    {:ok, ins_fts} =
      Sqlite3.prepare(dst, "insert into verse_fts(rowid, text) values (?1, ?2)")

    try do
      stream_verses(src, read_stmt, dst, ins_doc, ins_fts, nil, [])
    after
      Sqlite3.release(src, read_stmt)
      Sqlite3.release(dst, ins_doc)
      Sqlite3.release(dst, ins_fts)
    end
  end

  defp stream_verses(src, read_stmt, dst, ins_doc, ins_fts, current, acc) do
    case Sqlite3.step(src, read_stmt) do
      {:row, [vid, eid, ename, lang, work, bid, bname, chap, vnum, before_s, text_s, after_s]} ->
        piece = [before_s, text_s, after_s]

        case current do
          nil ->
            meta = {vid, eid, ename, lang, work, bid, bname, chap, vnum}
            stream_verses(src, read_stmt, dst, ins_doc, ins_fts, meta, [piece])

          {^vid, _, _, _, _, _, _, _, _} ->
            stream_verses(src, read_stmt, dst, ins_doc, ins_fts, current, [piece | acc])

          prev ->
            flush_verse(dst, ins_doc, ins_fts, prev, acc)
            meta = {vid, eid, ename, lang, work, bid, bname, chap, vnum}
            stream_verses(src, read_stmt, dst, ins_doc, ins_fts, meta, [piece])
        end

      :done ->
        if current, do: flush_verse(dst, ins_doc, ins_fts, current, acc)
        :ok
    end
  end

  defp flush_verse(
         dst,
         ins_doc,
         ins_fts,
         {vid, eid, ename, lang, work, bid, bname, chap, vnum},
         acc
       ) do
    text = acc |> Enum.reverse() |> IO.iodata_to_binary() |> String.trim()
    eslug = Scripture.edition_slug(ename)
    bslug = Scripture.book_slug(bname)

    :ok =
      Sqlite3.bind(ins_doc, [
        vid,
        eid,
        eslug,
        ename,
        lang,
        work,
        bid,
        bslug,
        bname,
        chap,
        vnum,
        text
      ])

    :done = Sqlite3.step(dst, ins_doc)
    :ok = Sqlite3.reset(ins_doc)

    :ok = Sqlite3.bind(ins_fts, [vid, text])
    :done = Sqlite3.step(dst, ins_fts)
    :ok = Sqlite3.reset(ins_fts)
  end

  defp has_table?(db, name) do
    {:ok, stmt} =
      Sqlite3.prepare(db, "select 1 from sqlite_master where type = 'table' and name = ?1")

    try do
      :ok = Sqlite3.bind(stmt, [name])
      match?({:row, _}, Sqlite3.step(db, stmt))
    after
      Sqlite3.release(db, stmt)
    end
  end

  defp index_notes(src, dst) do
    {:ok, read_stmt} =
      Sqlite3.prepare(
        src,
        """
        select s.id, k.name, s.text,
               cb.name, ce.name, c.number,
               bb.name,
               vr.name,
               vrb.name, vre.name, vrc.number, vrv.number,
               vrlb.name, vrlc.number, vrlv.number
        from summary s
        join summary_kind k on k.id = s.summary_kind_id
        left join chapter c on c.id = s.chapter_id
        left join book cb on cb.id = c.book_id
        left join edition ce on ce.id = c.edition_id
        left join book bb on bb.id = s.book_id
        left join verse_range vr on vr.id = s.verse_range_id
        left join word vrw on vrw.id = vr.first_word_id
        left join verse vrv on vrv.id = vrw.verse_id
        left join chapter vrc on vrc.id = vrv.chapter_id
        left join book vrb on vrb.id = vrc.book_id
        left join edition vre on vre.id = vrc.edition_id
        left join word vrlw on vrlw.id = vr.last_word_id
        left join verse vrlv on vrlv.id = vrlw.verse_id
        left join chapter vrlc on vrlc.id = vrlv.chapter_id
        left join book vrlb on vrlb.id = vrlc.book_id
        order by s.id
        """
      )

    {:ok, ins_doc} =
      Sqlite3.prepare(
        dst,
        """
        insert into note_doc (summary_id, kind, scope, reference, edition_slug, book_slug, chapter, text)
        values (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?8)
        """
      )

    {:ok, ins_fts} =
      Sqlite3.prepare(dst, "insert into note_fts(rowid, text) values (?1, ?2)")

    try do
      {:ok, rows} = Sqlite3.fetch_all(src, read_stmt)

      for row <- rows do
        [
          sid,
          kind,
          text,
          cb_name,
          ce_name,
          c_num,
          bb_name,
          vr_name,
          vrb_name,
          vre_name,
          vrc_num,
          vrv_num,
          vrlb_name,
          vrlc_num,
          vrlv_num
        ] = row

        {scope, ref_text, eslug, bslug, chap} =
          cond do
            cb_name != nil ->
              {"chapter", "#{cb_name} #{c_num}", Scripture.edition_slug(ce_name),
               Scripture.book_slug(cb_name), c_num}

            bb_name != nil ->
              {"book", bb_name, nil, Scripture.book_slug(bb_name), nil}

            vr_name != nil ->
              ref_str =
                if vrb_name != nil do
                  first = %{book_name: vrb_name, chapter: vrc_num, verse: vrv_num}
                  last = %{book_name: vrlb_name, chapter: vrlc_num, verse: vrlv_num}
                  "#{vr_name} (#{Scripture.reference(first, last)})"
                else
                  vr_name
                end

              {"passage", ref_str, vre_name && Scripture.edition_slug(vre_name),
               vrb_name && Scripture.book_slug(vrb_name), vrc_num}

            true ->
              {"corpus", "Corpus", nil, nil, nil}
          end

        :ok = Sqlite3.bind(ins_doc, [sid, kind, scope, ref_text, eslug, bslug, chap, text])
        :done = Sqlite3.step(dst, ins_doc)
        :ok = Sqlite3.reset(ins_doc)

        :ok = Sqlite3.bind(ins_fts, [sid, "#{ref_text} #{text}"])
        :done = Sqlite3.step(dst, ins_fts)
        :ok = Sqlite3.reset(ins_fts)
      end
    after
      Sqlite3.release(src, read_stmt)
      Sqlite3.release(dst, ins_doc)
      Sqlite3.release(dst, ins_fts)
    end
  end

  ## Tokenization & helpers

  defp search_pool do
    case Database.get(@version) do
      %{search_pool: pool} when not is_nil(pool) -> pool
      _ -> nil
    end
  end

  defp normalize_query(text) do
    text
    |> String.replace(~r/[“”„‟"«»]/u, " ")
    |> String.replace(~r/[‘’‚‛']/u, "'")
    |> String.replace(~r/[\x{2014}\x{2013}-]+/u, " ")
    |> String.trim()
  end

  defp tokenize(text) do
    Regex.scan(~r/[\p{L}\p{N}]+/u, String.downcase(text))
    |> List.flatten()
    |> Enum.reject(&(&1 == ""))
  end

  defp content_tokens(tokens) do
    tokens
    |> Enum.reject(&MapSet.member?(@stopwords, &1))
    |> Enum.uniq()
  end

  defp phrase_expr(tokens), do: "\"" <> Enum.join(tokens, " ") <> "\""
  defp and_expr(tokens), do: Enum.map_join(tokens, " AND ", &quote_token/1)
  defp or_expr(tokens), do: Enum.map_join(tokens, " OR ", &quote_token/1)
  defp quote_token(token), do: "\"" <> token <> "\""

  defp min_overlap(n) when n <= 2, do: 1
  defp min_overlap(n), do: max(2, ceil(n * 0.4))

  defp overlap_score(verse_text, content_words) do
    verse_tokens = verse_text |> tokenize() |> MapSet.new()

    Enum.count(content_words, fn word ->
      MapSet.member?(verse_tokens, word) or
        (String.length(word) >= 4 and
           Enum.any?(verse_tokens, &String.starts_with?(&1, String.slice(word, 0, 4))))
    end)
  end

  defp clamp_limit(limit, default \\ @default_limit)

  defp clamp_limit(limit, _default) when is_integer(limit) and limit > 0,
    do: min(limit, @max_limit)

  defp clamp_limit(_limit, default), do: default

  defp non_empty(val) when is_binary(val) do
    case String.trim(val) do
      "" -> nil
      trimmed -> trimmed
    end
  end

  defp non_empty(_), do: nil

  defp escape_like(text) do
    text
    |> String.replace("\\", "\\\\")
    |> String.replace("%", "\\%")
    |> String.replace("_", "\\_")
  end

  defp normalize_language_filter(nil), do: nil

  defp normalize_language_filter(lang) when is_binary(lang) do
    case lang |> String.trim() |> String.downcase() do
      v when v in ["hebrew", "hbo", "heb"] -> "hbo"
      v when v in ["greek", "grc", "grk"] -> "grc"
      v when v in ["aramaic", "arc"] -> "arc"
      "" -> nil
      other -> other
    end
  end

  defp normalize_language_filter(_), do: nil

  defp reader_path(%{edition: e, book: b, chapter: c, verse: nil}), do: "/read/#{e}/#{b}/#{c}"

  defp reader_path(%{edition: e, book: b, chapter: c, verse: v}),
    do: "/read/#{e}/#{b}/#{c}?v=#{v}"

  defp rows_to_maps(rows, columns) when is_list(rows) and is_list(columns) do
    # Support both (rows, columns) and (columns, rows) defensively only where needed
    keys = Enum.map(columns, &String.to_atom/1)
    Enum.map(rows, &(keys |> Enum.zip(&1) |> Map.new()))
  end
end
