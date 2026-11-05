defmodule CorpusWeb.StatusTest do
  use CorpusWeb.ConnCase, async: false

  @token String.duplicate("t", 40)

  setup do
    previous = Application.get_env(:corpus, :status_token)
    Application.put_env(:corpus, :status_token, @token)
    on_exit(fn -> Application.put_env(:corpus, :status_token, previous) end)
  end

  defp authorized(conn), do: put_req_header(conn, "authorization", "Bearer " <> @token)

  test "looks like a missing page without the token", %{conn: conn} do
    assert conn |> get("/_status/metrics") |> response(404)

    assert conn
           |> put_req_header("authorization", "Bearer wrong")
           |> get("/_status/errors")
           |> response(404)
  end

  test "serves metrics with the token", %{conn: conn} do
    CorpusWeb.Status.measure_live_sockets()
    body = conn |> authorized() |> get("/_status/metrics") |> response(200)
    assert body =~ "status_live_sockets"
  end

  test "lists recent errors with the token", %{conn: conn} do
    conn = conn |> authorized() |> get("/_status/errors")
    assert Jason.decode!(response(conn, 200)) == []
  end
end
