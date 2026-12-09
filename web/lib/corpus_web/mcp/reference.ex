defmodule CorpusWeb.Mcp.Reference do
  @moduledoc """
  Parses natural scripture references such as `"John 3:16"`, `"1 Ne 3:7-8"`,
  `"Alma 32:21–23"`, `"D&C 121:7"`, `"JS-H 1:17"`, or `"Psalm 23"` against
  the installed editions and books.
  """

  alias Corpus.Scripture

  @abbreviations %{
    # Old Testament
    "gen" => "genesis",
    "ge" => "genesis",
    "ex" => "exodus",
    "exod" => "exodus",
    "lev" => "leviticus",
    "le" => "leviticus",
    "num" => "numbers",
    "nu" => "numbers",
    "deut" => "deuteronomy",
    "dt" => "deuteronomy",
    "josh" => "joshua",
    "judg" => "judges",
    "jdg" => "judges",
    "1 sam" => "1-samuel",
    "1sa" => "1-samuel",
    "2 sam" => "2-samuel",
    "2sa" => "2-samuel",
    "1 kgs" => "1-kings",
    "1 ki" => "1-kings",
    "1ki" => "1-kings",
    "2 kgs" => "2-kings",
    "2 ki" => "2-kings",
    "2ki" => "2-kings",
    "1 chr" => "1-chronicles",
    "1 chron" => "1-chronicles",
    "2 chr" => "2-chronicles",
    "2 chron" => "2-chronicles",
    "neh" => "nehemiah",
    "esth" => "esther",
    "ps" => "psalms",
    "psa" => "psalms",
    "psalm" => "psalms",
    "prov" => "proverbs",
    "pr" => "proverbs",
    "eccl" => "ecclesiastes",
    "ecc" => "ecclesiastes",
    "song" => "song-of-solomon",
    "sos" => "song-of-solomon",
    "isa" => "isaiah",
    "jer" => "jeremiah",
    "lam" => "lamentations",
    "ezek" => "ezekiel",
    "eze" => "ezekiel",
    "dan" => "daniel",
    "hos" => "hosea",
    "obad" => "obadiah",
    "mic" => "micah",
    "nah" => "nahum",
    "hab" => "habakkuk",
    "zeph" => "zephaniah",
    "hag" => "haggai",
    "zech" => "zechariah",
    "mal" => "malachi",
    # New Testament
    "matt" => "matthew",
    "mt" => "matthew",
    "mk" => "mark",
    "mrk" => "mark",
    "lk" => "luke",
    "luk" => "luke",
    "jn" => "john",
    "jhn" => "john",
    "rom" => "romans",
    "1 cor" => "1-corinthians",
    "2 cor" => "2-corinthians",
    "gal" => "galatians",
    "eph" => "ephesians",
    "phil" => "philippians",
    "php" => "philippians",
    "col" => "colossians",
    "1 thes" => "1-thessalonians",
    "1 thess" => "1-thessalonians",
    "2 thes" => "2-thessalonians",
    "2 thess" => "2-thessalonians",
    "1 tim" => "1-timothy",
    "2 tim" => "2-timothy",
    "phlm" => "philemon",
    "philem" => "philemon",
    "heb" => "hebrews",
    "jas" => "james",
    "1 pet" => "1-peter",
    "1 pe" => "1-peter",
    "2 pet" => "2-peter",
    "2 pe" => "2-peter",
    "1 jn" => "1-john",
    "1 john" => "1-john",
    "2 jn" => "2-john",
    "2 john" => "2-john",
    "3 jn" => "3-john",
    "3 john" => "3-john",
    "rev" => "revelation",
    # Book of Mormon
    "1 ne" => "1-nephi",
    "1ne" => "1-nephi",
    "first nephi" => "1-nephi",
    "2 ne" => "2-nephi",
    "2ne" => "2-nephi",
    "second nephi" => "2-nephi",
    "3 ne" => "3-nephi",
    "3ne" => "3-nephi",
    "third nephi" => "3-nephi",
    "4 ne" => "4-nephi",
    "4ne" => "4-nephi",
    "fourth nephi" => "4-nephi",
    "w of m" => "words-of-mormon",
    "wom" => "words-of-mormon",
    "mos" => "mosiah",
    "hel" => "helaman",
    "morm" => "mormon",
    "eth" => "ether",
    "moro" => "moroni",
    # Doctrine and Covenants
    "d&c" => "doctrine-and-covenants",
    "dc" => "doctrine-and-covenants",
    "d & c" => "doctrine-and-covenants",
    "d and c" => "doctrine-and-covenants",
    "od" => "official-declarations",
    # Pearl of Great Price
    "abr" => "abraham",
    "js-m" => "joseph-smith-matthew",
    "jsm" => "joseph-smith-matthew",
    "js-h" => "joseph-smith-history",
    "jsh" => "joseph-smith-history",
    "a of f" => "articles-of-faith",
    "aof" => "articles-of-faith"
  }

  @ref_regex ~r/^(.+?)\s+(\d+)(?:\s*:\s*(\d+)(?:\s*[-\x{2013}\x{2014}]\s*(\d+))?)?$/u

  @doc """
  Parses `input` into `{:ok, %{edition, book, chapter, verse_start, verse_end}}`
  or `{:error, message}`.
  """
  def parse(input, edition_override \\ nil) when is_binary(input) do
    trimmed =
      input
      |> String.trim()
      |> String.replace(~r/\s+/, " ")

    with [_, raw_book, chap_s | rest] <- Regex.run(@ref_regex, trimmed),
         {chapter, ""} <- Integer.parse(chap_s),
         {verse_start, verse_end} <- parse_verses(rest),
         {:ok, edition, book} <- resolve_book(raw_book, edition_override),
         :ok <- check_chapter(book, chapter) do
      {:ok,
       %{
         edition: edition.slug,
         edition_name: edition.name,
         book: book.slug,
         book_name: book.name,
         chapter: chapter,
         verse_start: verse_start,
         verse_end: verse_end
       }}
    else
      nil ->
        {:error,
         "Could not parse reference #{inspect(input)}. Use a format like \"John 3:16\", \"Alma 32:21-23\", or \"1 Nephi 3\"."}

      {:error, _} = err ->
        err

      _ ->
        {:error, "Invalid chapter or verse number in #{inspect(input)}."}
    end
  end

  defp parse_verses([]), do: {nil, nil}
  defp parse_verses([""]), do: {nil, nil}

  defp parse_verses([v_start]) do
    v = String.to_integer(v_start)
    {v, v}
  end

  defp parse_verses([v_start, ""]) do
    v = String.to_integer(v_start)
    {v, v}
  end

  defp parse_verses([v_start, v_end]) do
    s = String.to_integer(v_start)
    e = String.to_integer(v_end)
    if e >= s, do: {s, e}, else: {e, s}
  end

  defp resolve_book(raw_book, edition_override) do
    editions = Scripture.editions()

    if editions == [] do
      {:error, "No scripture release is installed yet."}
    else
      candidate_editions = filter_editions(editions, edition_override)

      if candidate_editions == [] do
        available = Enum.map_join(editions, ", ", & &1.slug)

        {:error,
         "Unknown edition #{inspect(edition_override)}. Available editions: #{available}."}
      else
        norm = normalize_book(raw_book)
        slug_hint = Map.get(@abbreviations, norm, Scripture.book_slug(norm))

        match =
          find_book(candidate_editions, fn book ->
            book.slug == slug_hint or normalize_book(book.name) == norm
          end) ||
            find_book(candidate_editions, fn book ->
              String.starts_with?(book.slug, slug_hint) or
                String.starts_with?(normalize_book(book.name), norm)
            end)

        case match do
          {edition, book} ->
            {:ok, edition, book}

          nil ->
            {:error,
             "Could not find book #{inspect(raw_book)}. Check the spelling or use `search_verses`."}
        end
      end
    end
  end

  defp filter_editions(editions, nil) do
    # Prefer English editions first so "Genesis 1:1" resolves to KJV unless `edition: "wlc"` is requested
    {english, others} = Enum.split_with(editions, &(&1.language == "en"))
    english ++ others
  end

  defp filter_editions(editions, override) when is_binary(override) do
    trimmed = override |> String.trim() |> String.downcase()

    if trimmed == "" do
      filter_editions(editions, nil)
    else
      Enum.filter(editions, fn e ->
        String.downcase(e.slug) == trimmed or String.downcase(e.name) == trimmed
      end)
    end
  end

  defp filter_editions(editions, _), do: filter_editions(editions, nil)

  defp find_book(editions, predicate) do
    Enum.find_value(editions, fn edition ->
      case Enum.find(edition.books, predicate) do
        nil -> nil
        book -> {edition, book}
      end
    end)
  end

  defp check_chapter(book, chapter) do
    if Enum.any?(book.chapters, &(&1.number == chapter)) do
      :ok
    else
      max_ch = book.chapters |> Enum.map(& &1.number) |> Enum.max(fn -> 0 end)
      {:error, "#{book.name} has no chapter #{chapter} (chapters 1-#{max_ch})."}
    end
  end

  defp normalize_book(text) do
    text
    |> String.trim()
    |> String.downcase()
    |> String.replace(".", "")
    |> String.replace(~r/[\x{2014}\x{2013}]/u, "-")
    |> String.replace(~r/\s+/, " ")
  end
end
