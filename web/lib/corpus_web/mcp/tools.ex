defmodule CorpusWeb.Mcp.Tools do
  @moduledoc """
  Read-only MCP tool catalog and execution for Standard Works Corpus.
  """

  alias Corpus.{Database, Query, Scripture, Search, Versions}
  alias CorpusWeb.Mcp.{Reference, Urls}

  @version "v1"
  @max_context_verses 10

  @read_only_annotations %{
    readOnlyHint: true,
    destructiveHint: false,
    idempotentHint: true,
    openWorldHint: false
  }

  @tools [
    %{
      name: "search_verses",
      title: "Search Scripture Verses",
      description:
        "Full-text search across the Standard Works (Bible KJV, Book of Mormon, Doctrine & Covenants, Pearl of Great Price, plus optional Hebrew WLC and Greek SBLGNT). Automatically tries exact phrase, then all words, then relaxed paraphrase fallback so slightly misquoted or paraphrased verses are still found. Always call this before claiming a quote does or does not exist.",
      inputSchema: %{
        type: "object",
        properties: %{
          query: %{
            type: "string",
            description: "Phrase, keywords, or remembered quote to search for."
          },
          edition: %{
            type: "string",
            description:
              "Optional edition slug filter: kjv, book-of-mormon, doctrine-and-covenants, pearl-of-great-price, wlc, sblgnt."
          },
          work: %{
            type: "string",
            description:
              "Optional work filter: Bible, Book of Mormon, Doctrine and Covenants, Pearl of Great Price."
          },
          book: %{
            type: "string",
            description:
              "Optional book name or slug filter (e.g. \"Alma\", \"1-nephi\", \"Isaiah\")."
          },
          exact: %{
            type: "boolean",
            description: "When true, require an exact phrase match with no paraphrase fallback."
          },
          include_originals: %{
            type: "boolean",
            description:
              "When true and no edition is set, also search Hebrew (wlc) and Greek (sblgnt)."
          },
          limit: %{
            type: "integer",
            description: "Maximum results to return (default 15, max 50)."
          }
        },
        required: ["query"]
      }
    },
    %{
      name: "read_passage",
      title: "Read Scripture Passage",
      description:
        "Reads exact verbatim verse text for a scripture reference such as \"John 3:16\", \"Alma 32:21-26\", \"1 Nephi 3\", or \"D&C 121:7-8\", with optional surrounding context verses and chapter study notes.",
      inputSchema: %{
        type: "object",
        properties: %{
          reference: %{
            type: "string",
            description: "Scripture reference (e.g. \"John 3:16\", \"1 Ne 3:7-8\", \"D&C 4\")."
          },
          edition: %{
            type: "string",
            description:
              "Optional edition slug (defaults to the book's English edition; pass \"wlc\" or \"sblgnt\" for Hebrew/Greek)."
          },
          context_verses: %{
            type: "integer",
            description:
              "Number of extra verses to include before and after the range (0-10, default 0)."
          },
          include_notes: %{
            type: "boolean",
            description: "Include chapter study notes (default false)."
          }
        },
        required: ["reference"]
      }
    },
    %{
      name: "get_verse_details",
      title: "Get Verse Cross-References & Analysis",
      description:
        "Returns everything known about a verse: exact text, typed cross-references (quotes, allusions, parallels, fulfillments with excerpts), speakers and listeners, settings, dates, people/places mentioned, literary structures, named passages with study notes, and word-by-word original Hebrew/Greek alignments with Strong's numbers and morphology.",
      inputSchema: %{
        type: "object",
        properties: %{
          reference: %{
            type: "string",
            description:
              "Single-verse reference (e.g. \"John 3:16\", \"Genesis 1:1\", \"1 Nephi 3:7\")."
          },
          edition: %{
            type: "string",
            description: "Optional edition slug when using `reference`."
          },
          verse_id: %{
            type: "integer",
            description: "Exact `verse_id` from a prior tool result (alternative to `reference`)."
          },
          include_originals: %{
            type: "boolean",
            description:
              "Include aligned Hebrew/Greek word details and Strong's numbers (default true)."
          }
        }
      }
    },
    %{
      name: "search_original_words",
      title: "Search Hebrew & Greek Headwords",
      description:
        "Looks up original Hebrew (Westminster Leningrad Codex) and Greek (SBL Greek New Testament) headwords by Strong's number (e.g. \"H7225\", \"G3056\"), original script (e.g. \"λόγος\", \"רֵאשִׁית\"), or English gloss (e.g. \"beginning\", \"love\"), showing KJV translations and sample verses.",
      inputSchema: %{
        type: "object",
        properties: %{
          query: %{
            type: "string",
            description: "Strong's number, Hebrew/Greek word, or English gloss."
          },
          language: %{
            type: "string",
            description: "Optional language filter: \"hebrew\" (hbo) or \"greek\" (grc)."
          },
          limit: %{
            type: "integer",
            description: "Maximum headwords to return (default 10, max 50)."
          }
        },
        required: ["query"]
      }
    },
    %{
      name: "search_notes",
      title: "Search Study Notes",
      description:
        "Full-text search across chapter, book, and passage study notes (doctrines, key verses, and thematic summaries).",
      inputSchema: %{
        type: "object",
        properties: %{
          query: %{
            type: "string",
            description: "Topic or keywords to search for in study notes."
          },
          kind: %{
            type: "string",
            description: "Optional note kind filter (e.g. \"Doctrine\", \"Key verses\")."
          },
          limit: %{
            type: "integer",
            description: "Maximum notes to return (default 15, max 50)."
          }
        },
        required: ["query"]
      }
    },
    %{
      name: "search_entities",
      title: "Search People, Places & Groups",
      description:
        "Searches tagged entities (people, places, groups, and alternate names/titles such as \"Moshe\" or \"son of Lehi\") and returns entity IDs for `get_entity`.",
      inputSchema: %{
        type: "object",
        properties: %{
          query: %{
            type: "string",
            description: "Name, title, or description keyword to search."
          },
          type: %{
            type: "string",
            description:
              "Optional entity type filter (e.g. \"Person\", \"Place\", \"City\", \"Group\")."
          },
          limit: %{
            type: "integer",
            description: "Maximum entities to return (default 15, max 50)."
          }
        },
        required: ["query"]
      }
    },
    %{
      name: "get_entity",
      title: "Get Entity Profile",
      description:
        "Returns a full profile for a person, place, or group by `id`: description, alternate names, relationships both ways, journeys (with distance/days), books they are named in, and passages about them.",
      inputSchema: %{
        type: "object",
        properties: %{
          id: %{
            type: "integer",
            description: "Entity id from `search_entities` or `get_verse_details`."
          }
        },
        required: ["id"]
      }
    },
    %{
      name: "get_guide",
      title: "Get SQL Schema & Guide",
      description:
        "Returns the complete database guide and table schema for Standard Works Corpus. Read this before writing custom SQL queries with `query`.",
      inputSchema: %{
        type: "object",
        properties: %{}
      }
    },
    %{
      name: "query",
      title: "Run Read-Only SQL",
      description:
        "Runs one read-only SQLite SELECT query against the v1 Standard Works Corpus database. Ideal for aggregations, counts, speeches, journeys, dates, and cross-book studies. Call `get_guide` first if you need exact table and column names.",
      inputSchema: %{
        type: "object",
        properties: %{
          sql: %{
            type: "string",
            description: "One read-only SQLite SELECT (or WITH ... SELECT) statement."
          }
        },
        required: ["sql"]
      }
    }
  ]

  def list do
    Enum.map(@tools, &Map.put(&1, :annotations, @read_only_annotations))
  end

  def find(name) when is_binary(name), do: Enum.find(@tools, &(&1.name == name))
  def find(_), do: nil

  def call(%{name: name}, args) when is_map(args) do
    case execute(name, args) do
      {:ok, data} ->
        %{
          content: [%{type: "text", text: Jason.encode!(data, pretty: true)}],
          isError: false
        }

      {:error, message} ->
        %{
          content: [%{type: "text", text: message}],
          isError: true
        }
    end
  end

  ## Implementations

  defp execute("search_verses", args) do
    with {:ok, query} <- required_string(args, "query") do
      opts = [
        edition: args["edition"],
        work: args["work"],
        book: args["book"],
        exact: args["exact"] == true,
        include_originals: args["include_originals"] == true,
        limit: args["limit"]
      ]

      case Search.verses(query, opts) do
        {:ok, result} ->
          site = Urls.site_url()

          results =
            Enum.map(result.results, fn hit ->
              hit
              |> Map.put(:url, site <> hit.reader_path)
              |> Map.delete(:reader_path)
            end)

          {:ok, Map.put(result, :results, results)}

        {:error, :unavailable} ->
          {:error, "No scripture release is installed yet."}
      end
    end
  end

  defp execute("read_passage", args) do
    with {:ok, ref_str} <- required_string(args, "reference"),
         {:ok, parsed} <- Reference.parse(ref_str, args["edition"]),
         %{} = chapter <- Scripture.chapter(parsed.edition, parsed.book, parsed.chapter) do
      ctx_n = clamp_int(args["context_verses"], 0, 0, @max_context_verses)
      verses = select_verses(chapter.verses, parsed.verse_start, parsed.verse_end, ctx_n)

      if verses == [] do
        max_v = chapter.verses |> Enum.map(& &1.number) |> Enum.max(fn -> 0 end)
        {:error, "#{parsed.book_name} #{parsed.chapter} has verses 1-#{max_v}."}
      else
        first_v = List.first(verses).number
        last_v = List.last(verses).number

        first_loc = %{
          edition: parsed.edition,
          book: parsed.book,
          book_name: parsed.book_name,
          chapter: parsed.chapter,
          verse: first_v
        }

        last_loc = %{first_loc | verse: last_v}
        site = Urls.site_url()

        payload = %{
          reference: Scripture.reference(first_loc, last_loc),
          edition: parsed.edition,
          edition_name: parsed.edition_name,
          language: chapter.edition.language,
          book: parsed.book_name,
          chapter: parsed.chapter,
          heading: chapter.heading && join_words(chapter.heading.words),
          url: "#{site}/read/#{parsed.edition}/#{parsed.book}/#{parsed.chapter}?v=#{first_v}",
          verses:
            Enum.map(verses, fn v ->
              %{
                verse_id: v.id,
                verse: v.number,
                text: join_words(v.words)
              }
            end)
        }

        payload =
          if args["include_notes"] == true do
            Map.put(payload, :notes, chapter.notes)
          else
            payload
          end

        {:ok, payload}
      end
    else
      nil -> {:error, "Passage not found."}
      {:error, _} = err -> err
    end
  end

  defp execute("get_verse_details", args) do
    include_originals? = Map.get(args, "include_originals", true) != false

    with {:ok, verse_id, words} <- resolve_verse_target(args),
         %{} = details <- Scripture.verse(verse_id) do
      site = Urls.site_url()
      loc = details.location

      payload = %{
        verse_id: details.id,
        reference: details.reference,
        edition: loc.edition,
        url: "#{site}/read/#{loc.edition}/#{loc.book}/#{loc.chapter}?v=#{loc.verse}",
        text: join_words(words),
        speeches:
          Enum.map(details.speeches, fn s ->
            %{
              mode: s.mode,
              speakers: s.speakers,
              listeners: s.listeners,
              through: s.through,
              range: s.range.reference
            }
          end),
        settings: details.settings,
        dates: details.dates,
        named_entities: details.named,
        about_entities: details.about,
        links:
          Enum.map(details.links, fn l ->
            %{
              kind: l.kind,
              reference: l.range.reference,
              edition: l.range.first.edition,
              excerpt: l.text
            }
          end),
        structures:
          Enum.map(details.structures, fn st ->
            %{kind: st.kind, range: st.range.reference}
          end),
        passages:
          Enum.map(details.passages, fn p ->
            %{name: p.name, range: p.range.reference, notes: p.notes}
          end)
      }

      payload =
        if include_originals? do
          Map.put(payload, :word_alignments, verse_word_alignments(words))
        else
          payload
        end

      {:ok, payload}
    else
      nil -> {:error, "Verse not found."}
      {:error, _} = err -> err
    end
  end

  defp execute("search_original_words", args) do
    with {:ok, query} <- required_string(args, "query") do
      case Search.original_words(query, language: args["language"], limit: args["limit"]) do
        {:ok, result} -> {:ok, result}
        {:error, :unavailable} -> {:error, "No scripture release is installed yet."}
      end
    end
  end

  defp execute("search_notes", args) do
    with {:ok, query} <- required_string(args, "query") do
      case Search.notes(query, kind: args["kind"], limit: args["limit"]) do
        {:ok, result} -> {:ok, result}
        {:error, :unavailable} -> {:error, "No scripture release is installed yet."}
      end
    end
  end

  defp execute("search_entities", args) do
    with {:ok, query} <- required_string(args, "query") do
      case Search.entities(query, type: args["type"], limit: args["limit"]) do
        {:ok, result} ->
          site = Urls.site_url()

          results =
            Enum.map(result.results, &Map.put(&1, :url, "#{site}/entities/#{&1.id}"))

          {:ok, Map.put(result, :results, results)}

        {:error, :unavailable} ->
          {:error, "No scripture release is installed yet."}
      end
    end
  end

  defp execute("get_entity", args) do
    case args["id"] do
      id when is_integer(id) and id > 0 ->
        case Scripture.entity(id) do
          nil ->
            {:error, "Entity #{id} was not found."}

          entity ->
            site = Urls.site_url()

            {:ok,
             %{
               id: entity.id,
               name: entity.name,
               type: entity.type,
               description: entity.description,
               url: "#{site}/entities/#{entity.id}",
               coordinates:
                 if(entity.latitude && entity.longitude,
                   do: %{latitude: entity.latitude, longitude: entity.longitude}
                 ),
               other_names: entity.names,
               relationships: entity.relationships,
               journeys: entity.journeys,
               named_in_books:
                 Enum.map(entity.named, fn b ->
                   base = %{edition: b.edition, book: b.book_name, count: b.count}

                   if Map.has_key?(b, :verses) do
                     Map.put(
                       base,
                       :sample_references,
                       b.verses |> Enum.take(12) |> Enum.map(&Scripture.reference/1)
                     )
                   else
                     base
                   end
                 end),
               about_in_books: entity.about
             }}
        end

      _ ->
        {:error,
         "`id` must be a positive integer. Call `search_entities` first to find entity ids."}
    end
  end

  defp execute("get_guide", _args) do
    guide = Versions.guide(@version) || ""
    schema = Versions.schema(@version)
    {:ok, %{version: @version, guide: guide, tables: schema}}
  end

  defp execute("query", args) do
    with {:ok, sql} <- required_string(args, "sql") do
      case Database.get(@version) do
        nil ->
          {:error, "No scripture release is installed yet."}

        db ->
          case Query.run(db, sql) do
            {:ok, result} -> {:ok, result}
            {:error, message} -> {:error, message}
            {:busy, message} -> {:error, message}
          end
      end
    end
  end

  ## Helpers

  defp resolve_verse_target(%{"verse_id" => id}) when is_integer(id) and id > 0 do
    case Database.get(@version) do
      nil ->
        {:error, "No scripture release is installed yet."}

      %{pool: pool} ->
        %{columns: cols, rows: rows} =
          Exqlite.query!(
            pool,
            "select id, position, before, text, after, supplied from word where verse_id = ?1 order by position",
            [id]
          )

        if rows == [] do
          {:error, "Verse #{id} was not found."}
        else
          keys = Enum.map(cols, &String.to_atom/1)

          words =
            Enum.map(rows, fn row ->
              m = keys |> Enum.zip(row) |> Map.new()
              %{m | supplied: m.supplied == 1}
            end)

          {:ok, id, words}
        end
    end
  end

  defp resolve_verse_target(%{"reference" => ref_str} = args) when is_binary(ref_str) do
    with {:ok, parsed} <- Reference.parse(ref_str, args["edition"]) do
      if is_nil(parsed.verse_start) do
        {:error,
         "Please specify a single verse (e.g. \"#{parsed.book_name} #{parsed.chapter}:1\"), not a whole chapter."}
      else
        case Scripture.find_verse(parsed.edition, parsed.book, parsed.chapter, parsed.verse_start) do
          nil ->
            {:error, "Verse #{ref_str} was not found."}

          verse ->
            {:ok, verse.id, verse.words}
        end
      end
    end
  end

  defp resolve_verse_target(_args) do
    {:error, "Provide either `reference` (e.g. \"John 3:16\") or `verse_id`."}
  end

  defp verse_word_alignments(words) do
    words
    |> Enum.map(fn w ->
      detail = Scripture.word(w.id)

      originals =
        if detail && detail.originals != [] do
          Enum.map(detail.originals, fn orig ->
            %{
              text: orig.text,
              headword: orig.headword,
              grammar: orig.grammar
            }
          end)
        else
          []
        end

      %{
        position: w.position,
        text: w.text,
        headword: detail && detail.headword,
        meaning: detail && detail.meaning && detail.meaning.gloss,
        originals: originals
      }
    end)
    |> Enum.filter(&(&1.originals != [] or &1.headword != nil))
  end

  defp select_verses(verses, nil, nil, _ctx_n), do: verses

  defp select_verses(verses, v_start, v_end, ctx_n) do
    lo = max(1, v_start - ctx_n)
    hi = v_end + ctx_n
    Enum.filter(verses, &(&1.number >= lo and &1.number <= hi))
  end

  defp join_words(words) do
    words
    |> Enum.map_join(&(&1.before <> &1.text <> &1.after))
    |> String.trim()
  end

  defp required_string(args, key) do
    case Map.get(args, key) do
      val when is_binary(val) ->
        case String.trim(val) do
          "" -> {:error, "`#{key}` must not be empty."}
          trimmed -> {:ok, trimmed}
        end

      _ ->
        {:error, "`#{key}` is required and must be a string."}
    end
  end

  defp clamp_int(val, _default, lo, hi) when is_integer(val), do: val |> max(lo) |> min(hi)
  defp clamp_int(_val, default, _lo, _hi), do: default
end
