defmodule CorpusWeb.McpControllerTest do
  use CorpusWeb.ConnCase, async: false

  @moduletag :tmp_dir
  @moduletag :reader
  setup :serve_fixture

  defp api_conn(conn, headers \\ []) do
    conn = %{conn | host: "api." <> conn.host}

    Enum.reduce(headers, conn, fn {k, v}, acc ->
      put_req_header(acc, k, v)
    end)
  end

  defp post_mcp(conn, payload, headers \\ []) do
    body = if is_binary(payload), do: payload, else: Jason.encode!(payload)

    conn
    |> api_conn([{"content-type", "application/json"} | headers])
    |> post("/mcp", body)
  end

  defp call_tool(conn, name, arguments \\ %{}, headers \\ []) do
    resp =
      post_mcp(
        conn,
        %{
          jsonrpc: "2.0",
          id: 1,
          method: "tools/call",
          params: %{name: name, arguments: arguments}
        },
        headers
      )

    assert resp.status == 200
    body = Jason.decode!(resp.resp_body)
    {body["result"], resp}
  end

  test "initialize negotiates version, sets session header, and advertises icons", %{conn: conn} do
    resp =
      post_mcp(conn, %{
        jsonrpc: "2.0",
        id: 1,
        method: "initialize",
        params: %{protocolVersion: "2025-11-25"}
      })

    assert resp.status == 200
    assert [session_id] = get_resp_header(resp, "mcp-session-id")
    assert byte_size(session_id) > 10

    body = Jason.decode!(resp.resp_body)
    result = body["result"]
    assert result["protocolVersion"] == "2025-11-25"
    assert result["serverInfo"]["name"] == "standard-works-corpus"
    assert result["serverInfo"]["title"] == "Standard Works Corpus"
    assert length(result["serverInfo"]["icons"]) == 2

    assert Enum.any?(
             result["serverInfo"]["icons"],
             &String.ends_with?(&1["src"], "/icon-512.png")
           )

    assert result["instructions"] =~ "search_verses"

    # Notification returns 202 empty body with valid session
    notif =
      post_mcp(
        build_conn(),
        %{jsonrpc: "2.0", method: "notifications/initialized"},
        [{"mcp-session-id", session_id}, {"mcp-protocol-version", "2025-11-25"}]
      )

    assert notif.status == 202
    assert notif.resp_body == ""
  end

  test "tools/list exposes all read-only scripture search tools", %{conn: conn} do
    resp = post_mcp(conn, %{jsonrpc: "2.0", id: "list", method: "tools/list"})
    assert resp.status == 200

    tools = Jason.decode!(resp.resp_body)["result"]["tools"]
    names = Enum.map(tools, & &1["name"])

    for expected <- ~w(
          search_verses read_passage get_verse_details search_original_words
          search_notes search_entities get_entity get_guide query
        ) do
      assert expected in names
    end

    assert Enum.all?(tools, &(&1["annotations"]["readOnlyHint"] == true))
  end

  test "search_verses finds exact and paraphrased quotes", %{conn: conn} do
    {res, _} = call_tool(conn, "search_verses", %{query: "I will go and do"})
    refute res["isError"]
    data = Jason.decode!(hd(res["content"])["text"])
    assert data["match_mode"] == "exact_phrase"
    assert [hit] = data["results"]
    assert hit["reference"] == "1 Nephi 3:7"
    assert hit["url"] =~ "/read/book-of-mormon/1-nephi/3?v=7"

    # Paraphrased / slightly wrong quote still finds the verse
    {res2, _} = call_tool(build_conn(), "search_verses", %{query: "earth was completely void"})
    refute res2["isError"]
    data2 = Jason.decode!(hd(res2["content"])["text"])
    assert data2["match_mode"] == "relaxed_paraphrase"
    assert Enum.any?(data2["results"], &(&1["reference"] == "Genesis 1:2"))
  end

  test "read_passage parses natural abbreviations, ranges, context, and notes", %{conn: conn} do
    {res, _} =
      call_tool(conn, "read_passage", %{
        reference: "Gen. 1:1",
        context_verses: 1,
        include_notes: true
      })

    refute res["isError"]
    data = Jason.decode!(hd(res["content"])["text"])
    assert data["reference"] == "Genesis 1:1-2"
    assert length(data["verses"]) == 2
    assert length(data["notes"]) == 2

    {nephi, _} = call_tool(build_conn(), "read_passage", %{reference: "1 Ne 3:7"})
    refute nephi["isError"]
    nephi_data = Jason.decode!(hd(nephi["content"])["text"])
    assert nephi_data["reference"] == "1 Nephi 3:7"
    assert hd(nephi_data["verses"])["text"] == "I will go and do."
  end

  test "get_verse_details returns cross-references, speeches, settings, and Greek/Hebrew", %{
    conn: conn
  } do
    {res, _} = call_tool(conn, "get_verse_details", %{reference: "John 1:1"})
    refute res["isError"]
    data = Jason.decode!(hd(res["content"])["text"])
    assert data["reference"] == "John 1:1"
    assert data["text"] == "In the beginning was the Word."

    assert Enum.any?(data["word_alignments"], fn w ->
             Enum.any?(w["originals"], &(&1["headword"]["strongs"] == "G3056"))
           end)

    {gen, _} = call_tool(build_conn(), "get_verse_details", %{reference: "Genesis 1:1"})
    gen_data = Jason.decode!(hd(gen["content"])["text"])
    assert gen_data["links"] != []
    assert gen_data["speeches"] != []
    assert gen_data["passages"] != []
  end

  test "original word, notes, entity, guide, and read-only SQL tools work", %{conn: conn} do
    {orig, _} = call_tool(conn, "search_original_words", %{query: "H7225"})
    refute orig["isError"]
    assert hd(Jason.decode!(hd(orig["content"])["text"])["results"])["text"] == "רֵאשִׁית"

    {notes, _} = call_tool(build_conn(), "search_notes", %{query: "Genesis"})
    refute notes["isError"]
    assert Jason.decode!(hd(notes["content"])["text"])["results"] != []

    {ents, _} = call_tool(build_conn(), "search_entities", %{query: "Moshe"})
    refute ents["isError"]
    moses = hd(Jason.decode!(hd(ents["content"])["text"])["results"])
    assert moses["id"] == 2

    {profile, _} = call_tool(build_conn(), "get_entity", %{id: 1})
    refute profile["isError"]
    nephi = Jason.decode!(hd(profile["content"])["text"])
    assert nephi["name"] == "Nephi"
    assert nephi["relationships"] != []
    assert nephi["journeys"] != []

    {guide, _} = call_tool(build_conn(), "get_guide")
    refute guide["isError"]
    assert Jason.decode!(hd(guide["content"])["text"])["version"] == "v1"

    {sql_ok, _} = call_tool(build_conn(), "query", %{sql: "select name from entity where id = 2"})
    refute sql_ok["isError"]
    assert Jason.decode!(hd(sql_ok["content"])["text"])["rows"] == [%{"name" => "Moses"}]

    {sql_denied, _} = call_tool(build_conn(), "query", %{sql: "delete from entity"})
    assert sql_denied["isError"]
  end

  test "transport handles CORS preflight, 405, invalid JSON, bad headers, and batches", %{
    conn: conn
  } do
    pre = conn |> api_conn() |> options("/mcp")
    assert pre.status == 204
    assert get_resp_header(pre, "access-control-allow-origin") == ["*"]
    assert hd(get_resp_header(pre, "access-control-allow-methods")) =~ "POST"

    get_resp = build_conn() |> api_conn() |> get("/mcp")
    assert get_resp.status == 405
    assert get_resp_header(get_resp, "allow") == ["POST"]

    del_resp = build_conn() |> api_conn() |> delete("/mcp")
    assert del_resp.status == 405

    bad_json = post_mcp(build_conn(), "{broken")
    assert bad_json.status == 400
    assert Jason.decode!(bad_json.resp_body)["error"]["code"] == -32_700

    bad_ver =
      post_mcp(
        build_conn(),
        %{jsonrpc: "2.0", id: 1, method: "ping"},
        [{"mcp-protocol-version", "1999-01-01"}]
      )

    assert bad_ver.status == 400

    bad_sess =
      post_mcp(
        build_conn(),
        %{jsonrpc: "2.0", id: 1, method: "ping"},
        [{"mcp-session-id", "not-a-valid-token"}]
      )

    assert bad_sess.status == 404

    # Batching allowed on 2025-03-26, rejected on 2025-11-25
    batch_ok =
      post_mcp(
        build_conn(),
        [%{jsonrpc: "2.0", id: 1, method: "ping"}, %{jsonrpc: "2.0", id: 2, method: "ping"}],
        [{"mcp-protocol-version", "2025-03-26"}]
      )

    assert batch_ok.status == 200
    assert length(Jason.decode!(batch_ok.resp_body)) == 2

    batch_no =
      post_mcp(
        build_conn(),
        [%{jsonrpc: "2.0", id: 1, method: "ping"}],
        [{"mcp-protocol-version", "2025-11-25"}]
      )

    assert batch_no.status == 200
    assert Jason.decode!(batch_no.resp_body)["error"]["code"] == -32_600
  end
end
