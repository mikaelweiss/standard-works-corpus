defmodule CorpusWeb.ShareControllerTest do
  use CorpusWeb.ConnCase, async: false

  defp api(conn), do: %{conn | host: "api.localhost"}

  defp device_token(conn) do
    %{"challenge" => challenge} =
      conn |> api() |> post("/v1/app/attest/challenge") |> json_response(200)

    %{"token" => token} =
      conn
      |> api()
      |> put_req_header("content-type", "application/json")
      |> post(
        "/v1/app/attest/register",
        Jason.encode!(%{
          dev_device_id: "share-#{System.unique_integer([:positive])}",
          challenge: challenge
        })
      )
      |> json_response(200)

    token
  end

  defp authed(conn, token) do
    conn
    |> api()
    |> put_req_header("authorization", "Bearer " <> token)
    |> put_req_header("content-type", "application/json")
  end

  defp share_path(url), do: URI.parse(url).path

  test "shares a chat, keeps its link when shared again, and turns it off", %{conn: conn} do
    token = device_token(conn)
    chat_id = "chat-#{System.unique_integer([:positive])}"

    assert %{"access" => "only_me"} =
             build_conn()
             |> authed(token)
             |> get("/v1/shares/chats/#{chat_id}")
             |> json_response(200)

    chat = %{
      title: "Faith in Alma",
      items: [
        %{type: "message", role: "user", text: "Where does Alma talk about faith?"},
        %{type: "message", role: "assistant", text: "**Alma 32:21** defines faith."},
        %{type: "artifact", title: "Faith notes", mime_type: "text/markdown", content: "# Notes"},
        %{
          type: "artifact",
          title: "Chart",
          mime_type: "text/html",
          content: "<script>alert(1)</script>"
        }
      ]
    }

    %{"url" => url} =
      build_conn()
      |> authed(token)
      |> put("/v1/shares/chats/#{chat_id}", Jason.encode!(chat))
      |> json_response(200)

    assert %{"access" => "anyone_with_link", "url" => ^url} =
             build_conn()
             |> authed(token)
             |> get("/v1/shares/chats/#{chat_id}")
             |> json_response(200)

    updated = put_in(chat.title, "Faith in Alma 32")

    assert %{"url" => ^url} =
             build_conn()
             |> authed(token)
             |> put("/v1/shares/chats/#{chat_id}", Jason.encode!(updated))
             |> json_response(200)

    page = build_conn() |> get(share_path(url))
    html = html_response(page, 200)
    assert html =~ "Faith in Alma 32"
    assert html =~ "Where does Alma talk about faith?"
    assert html =~ "**Alma 32:21** defines faith."
    assert html =~ ~s(sandbox="allow-scripts")
    assert html =~ "&lt;script&gt;alert(1)&lt;/script&gt;"
    assert html =~ ~s(name="robots" content="noindex, nofollow")
    assert get_resp_header(page, "x-robots-tag") == ["noindex, nofollow"]

    assert %{"access" => "only_me"} =
             build_conn()
             |> authed(token)
             |> delete("/v1/shares/chats/#{chat_id}")
             |> json_response(200)

    assert build_conn() |> get(share_path(url)) |> html_response(404) =~ "Link not found"
  end

  test "shares an artifact and rejects what can't be shown", %{conn: conn} do
    token = device_token(conn)

    %{"url" => url} =
      build_conn()
      |> authed(token)
      |> put(
        "/v1/shares/artifacts/artifact-1",
        Jason.encode!(%{
          title: "Verse counts",
          mime_type: "text/csv",
          content: "book,verses\nAlma,1000"
        })
      )
      |> json_response(200)

    html = build_conn() |> get(share_path(url)) |> html_response(200)
    assert html =~ "Shared artifact"
    assert html =~ "book,verses"

    assert %{"error" => %{"message" => message}} =
             build_conn()
             |> authed(token)
             |> put(
               "/v1/shares/artifacts/artifact-2",
               Jason.encode!(%{title: "Photo", mime_type: "image/png", content: "abc"})
             )
             |> json_response(400)

    assert message =~ "can't be shared"

    assert build_conn()
           |> api()
           |> put_req_header("content-type", "application/json")
           |> put("/v1/shares/artifacts/artifact-3", Jason.encode!(%{content: "x"}))
           |> json_response(401)
  end

  test "another device can't read or turn off a chat's link", %{conn: conn} do
    owner = device_token(conn)
    other = device_token(conn)
    chat_id = "chat-#{System.unique_integer([:positive])}"
    chat = %{title: "Mine", items: [%{type: "message", role: "user", text: "Hello"}]}

    %{"url" => url} =
      build_conn()
      |> authed(owner)
      |> put("/v1/shares/chats/#{chat_id}", Jason.encode!(chat))
      |> json_response(200)

    assert %{"access" => "only_me"} =
             build_conn()
             |> authed(other)
             |> get("/v1/shares/chats/#{chat_id}")
             |> json_response(200)

    build_conn() |> authed(other) |> delete("/v1/shares/chats/#{chat_id}") |> json_response(200)
    assert build_conn() |> get(share_path(url)) |> html_response(200) =~ "Hello"
  end
end
