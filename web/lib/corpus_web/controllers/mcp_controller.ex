defmodule CorpusWeb.McpController do
  @moduledoc """
  Streamable HTTP transport for the public, read-only Standard Works Corpus MCP
  server (`POST /mcp`).
  """

  use CorpusWeb, :controller

  alias Corpus.RateLimit
  alias CorpusWeb.Mcp.Server
  alias CorpusWeb.{CacheControl, SqlController}

  @max_body_bytes 262_144

  def post(conn, _params) do
    conn =
      conn
      |> CacheControl.no_store()
      |> put_resp_header("access-control-expose-headers", "Mcp-Session-Id")

    with {:ok, body, conn} <- read_body_capped(conn),
         {:ok, payload} <- decode(conn, body),
         {:ok, conn} <- check_protocol_version(conn, payload),
         {:ok, conn} <- check_session(conn, payload) do
      respond(conn, Server.handle(payload, context(conn)))
    else
      {:halt, conn} -> conn
    end
  end

  def method_not_allowed(conn, _params) do
    conn
    |> CacheControl.no_store()
    |> put_resp_header("allow", "POST")
    |> put_status(:method_not_allowed)
    |> json(%{
      jsonrpc: "2.0",
      id: nil,
      error: %{code: -32_000, message: "Method not allowed. Send JSON-RPC messages with POST."}
    })
  end

  def preflight(conn, _params) do
    conn
    |> put_resp_header("access-control-allow-methods", "POST, OPTIONS")
    |> put_resp_header(
      "access-control-allow-headers",
      "Content-Type, Accept, Mcp-Session-Id, MCP-Protocol-Version, Last-Event-ID"
    )
    |> put_resp_header("access-control-expose-headers", "Mcp-Session-Id")
    |> put_resp_header("access-control-max-age", "86400")
    |> send_resp(:no_content, "")
  end

  defp context(conn) do
    client = SqlController.client(conn)

    %{
      protocol_version: protocol_version(conn),
      rate_limit: fn fun -> RateLimit.run(client, fun) end
    }
  end

  defp protocol_version(conn) do
    case get_req_header(conn, "mcp-protocol-version") do
      [version | _] -> version
      [] -> conn.private[:mcp_session_version] || Server.fallback_version()
    end
  end

  defp read_body_capped(conn) do
    case Plug.Conn.read_body(conn, length: @max_body_bytes) do
      {:ok, body, conn} ->
        {:ok, body, conn}

      {:more, _chunk, conn} ->
        {:halt,
         conn
         |> put_status(:request_entity_too_large)
         |> json(
           Server.error(nil, -32_600, "Request body is larger than #{@max_body_bytes} bytes")
         )}

      {:error, _reason} ->
        {:halt, conn |> put_status(:bad_request) |> json(Server.parse_error())}
    end
  end

  defp decode(conn, body) do
    case Jason.decode(body) do
      {:ok, payload} when is_map(payload) or is_list(payload) ->
        {:ok, payload}

      {:ok, _other} ->
        {:halt,
         conn |> put_status(:bad_request) |> json(Server.error(nil, -32_600, "Invalid Request"))}

      {:error, _} ->
        {:halt, conn |> put_status(:bad_request) |> json(Server.parse_error())}
    end
  end

  defp initialize?(%{"method" => "initialize"}), do: true
  defp initialize?(_payload), do: false

  defp check_protocol_version(conn, payload) do
    case get_req_header(conn, "mcp-protocol-version") do
      [version | _] ->
        if initialize?(payload) or Server.supported_version?(version) do
          {:ok, conn}
        else
          {:halt,
           conn
           |> put_status(:bad_request)
           |> json(
             Server.error(nil, -32_600, "Unsupported MCP-Protocol-Version: #{version}", %{
               supported: Server.protocol_versions()
             })
           )}
        end

      [] ->
        {:ok, conn}
    end
  end

  defp check_session(conn, payload) do
    case get_req_header(conn, "mcp-session-id") do
      [id | _] ->
        if initialize?(payload) do
          {:ok, conn}
        else
          case Server.verify_session_id(id) do
            {:ok, version} ->
              {:ok, put_private(conn, :mcp_session_version, version)}

            :error ->
              {:halt,
               conn
               |> put_status(:not_found)
               |> json(Server.error(nil, -32_001, "Session not found. Initialize again."))}
          end
        end

      [] ->
        {:ok, conn}
    end
  end

  defp respond(conn, {:reply, response, meta}) do
    conn
    |> maybe_put_session_id(meta)
    |> json(response)
  end

  defp respond(conn, {:accepted, meta}) do
    conn
    |> maybe_put_session_id(meta)
    |> send_resp(:accepted, "")
  end

  defp maybe_put_session_id(conn, %{initialized: version}) do
    put_resp_header(conn, "mcp-session-id", Server.session_id(version))
  end

  defp maybe_put_session_id(conn, _meta), do: conn
end
