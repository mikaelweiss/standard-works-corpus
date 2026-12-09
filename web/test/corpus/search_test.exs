defmodule Corpus.SearchTest do
  use CorpusWeb.ConnCase, async: false

  alias Corpus.{Database, Search}

  @moduletag :tmp_dir
  @moduletag :reader
  setup :serve_fixture

  test "builds a sibling search index without adding tables to v1.db" do
    db = Database.get("v1")
    assert db.search_pool != nil
    assert File.exists?(db.search_path)
    refute Map.has_key?(db.tables, "verse_fts")
    refute Map.has_key?(db.tables, "verse_doc")
  end

  test "finds exact phrases, keyword matches, and paraphrased quotes" do
    {:ok, exact} = Search.verses("In the beginning was the Word")
    assert exact.match_mode == "exact_phrase"
    assert Enum.any?(exact.results, &(&1.reference == "John 1:1"))

    # Paraphrased / slightly misremembered quote with modern wording & extra word
    {:ok, paraphrase} = Search.verses("heavens were completely finished and done")
    assert paraphrase.match_mode == "relaxed_paraphrase"
    assert Enum.any?(paraphrase.results, &(&1.reference == "Genesis 2:1"))
  end

  test "filters verses by book, work, and edition" do
    {:ok, bom} = Search.verses("go and do", work: "Book of Mormon")
    assert [%{reference: "1 Nephi 3:7", edition: "book-of-mormon"}] = bom.results

    {:ok, kjv_only} = Search.verses("go and do", edition: "kjv")
    assert kjv_only.results == []

    {:ok, greek} = Search.verses("λόγος", edition: "sblgnt")
    assert Enum.any?(greek.results, &(&1.reference == "John 1:1" and &1.edition == "sblgnt"))
  end

  test "searches study notes with optional kind filter" do
    {:ok, notes} = Search.notes("Creation order")
    assert Enum.any?(notes.results, &(&1.text =~ "bringing order"))

    {:ok, key_verses} = Search.notes("opens the whole Bible", kind: "Key verses")
    assert [%{kind: "Key verses", reference: "Genesis 1"}] = key_verses.results
  end

  test "searches entities by canonical name, alternate name, and type" do
    {:ok, moshe} = Search.entities("Moshe")
    assert [%{id: 2, name: "Moses", other_names: ["Moshe"]}] = moshe.results

    {:ok, cities} = Search.entities("Salem", type: "City")
    assert [%{id: 5, name: "Jerusalem", type: "City"}] = cities.results
  end

  test "searches original Hebrew and Greek headwords by Strong's, script, or gloss" do
    {:ok, by_strongs} = Search.original_words("G3056")
    assert [%{text: "λόγος", strongs: "G3056", gloss: "word"} = logos] = by_strongs.results
    assert Enum.any?(logos.kjv_renderings, &(&1.english == "word"))
    assert Enum.any?(logos.sample_verses, &(&1.reference == "John 1:1"))

    {:ok, by_gloss} = Search.original_words("beginning", language: "hebrew")
    assert [%{strongs: "H7225", text: "רֵאשִׁית"}] = by_gloss.results
  end
end
