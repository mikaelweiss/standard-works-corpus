defmodule Corpus.AppProxy.Fireworks do
  @moduledoc false

  require Logger

  alias Corpus.AppProxy.{Config, Policy}

  @doc """
  Streams a sanitized Chat Completions request to Fireworks AI, forwarding SSE
  chunks directly onto `conn` and returning `{:ok, conn, usage}` or
  `{:error, status, message, conn}`.
  """
  def stream_chat(conn, sanitized_payload) do
    api_key = Config.fireworks_api_key()

    if not is_binary(api_key) or api_key == "" do
      {:error, 503, "Chat service is not configured yet.", conn}
    else
      url = String.trim_trailing(Config.fireworks_base_url(), "/") <> "/chat/completions"

      acc = %{
        conn: conn,
        started?: false,
        aborted?: false,
        status: nil,
        error_body: "",
        sse_buffer: "",
        output_bytes: 0,
        usage: nil
      }

      req_opts =
        [
          url: url,
          method: :post,
          headers: [
            {"authorization", "Bearer " <> api_key},
            {"content-type", "application/json"},
            {"accept", "text/event-stream"}
          ],
          json: sanitized_payload,
          receive_timeout: 120_000,
          retry: false,
          into: fn {:data, chunk}, {req, resp} ->
            state = Req.Response.get_private(resp, :proxy_state, acc)
            {action, next_state} = handle_chunk(chunk, resp.status, state)
            {action, {req, Req.Response.put_private(resp, :proxy_state, next_state)}}
          end
        ] ++ Config.fireworks_req_options()

      case Req.request(req_opts) do
        {:ok, resp} ->
          state = Req.Response.get_private(resp, :proxy_state, acc)
          finalize_stream(resp.status, state, sanitized_payload)

        {:error, reason} ->
          Logger.error("Fireworks proxy request failed: #{inspect(reason)}")
          {:error, 502, "Could not reach the language model. Please try again.", conn}
      end
    end
  end

  defp handle_chunk(chunk, status, state) when status in 200..299 do
    state = ensure_chunked_started(state)
    {sse_buffer, usage} = scan_sse_usage(state.sse_buffer <> chunk, state.usage)
    output_bytes = state.output_bytes + byte_size(chunk)

    case Plug.Conn.chunk(state.conn, chunk) do
      {:ok, conn} ->
        {:cont,
         %{state | conn: conn, sse_buffer: sse_buffer, usage: usage, output_bytes: output_bytes}}

      {:error, _reason} ->
        {:halt,
         %{
           state
           | aborted?: true,
             sse_buffer: sse_buffer,
             usage: usage,
             output_bytes: output_bytes
         }}
    end
  end

  defp handle_chunk(chunk, status, state) do
    error_body =
      if byte_size(state.error_body) < 4_096 do
        state.error_body <> chunk
      else
        state.error_body
      end

    {:cont, %{state | status: status, error_body: error_body}}
  end

  defp ensure_chunked_started(%{started?: true} = state), do: state

  defp ensure_chunked_started(%{conn: conn} = state) do
    conn =
      conn
      |> Plug.Conn.put_resp_content_type("text/event-stream")
      |> Plug.Conn.put_resp_header("cache-control", "no-cache, no-store")
      |> Plug.Conn.put_resp_header("x-accel-buffering", "no")
      |> Plug.Conn.send_chunked(200)

    %{state | conn: conn, started?: true}
  end

  defp finalize_stream(status, state, sanitized_payload) when status in 200..299 do
    usage =
      case state.usage do
        %{} = exact ->
          exact

        nil ->
          # Fall back to a conservative byte estimate when a client disconnects before the final usage chunk.
          %{
            input_tokens: Policy.estimate_prompt_tokens(sanitized_payload),
            cached_input_tokens: 0,
            output_tokens: max(div(state.output_bytes, 4), 1)
          }
      end

    conn = if state.started?, do: state.conn, else: ensure_chunked_started(state).conn
    {:ok, conn, usage}
  end

  defp finalize_stream(status, state, _sanitized_payload) do
    Logger.warning(
      "Fireworks upstream error #{status}: #{String.slice(state.error_body, 0, 500)}"
    )

    {client_status, message} =
      case status do
        429 ->
          {503, "The study assistant is temporarily busy. Please try again shortly."}

        s when s in 500..599 ->
          {502, "The language model had a temporary error. Please try again."}

        _ ->
          {502, "Could not complete your request right now."}
      end

    {:error, client_status, message, state.conn}
  end

  defp scan_sse_usage(buffer, current_usage) do
    parts = String.split(buffer, "\n")
    {complete_lines, [remainder]} = Enum.split(parts, -1)

    usage =
      Enum.reduce(complete_lines, current_usage, fn line, acc ->
        case extract_usage_from_line(String.trim(line)) do
          nil -> acc
          found -> found
        end
      end)

    {remainder, usage}
  end

  defp extract_usage_from_line("data: [DONE]"), do: nil

  defp extract_usage_from_line("data: " <> json_str) do
    case Jason.decode(json_str) do
      {:ok, %{"usage" => %{} = usage}} ->
        prompt = to_int(usage["prompt_tokens"])
        completion = to_int(usage["completion_tokens"])
        cached = to_int(get_in(usage, ["prompt_tokens_details", "cached_tokens"]))

        if prompt > 0 or completion > 0 do
          %{input_tokens: prompt, cached_input_tokens: cached, output_tokens: completion}
        end

      _ ->
        nil
    end
  end

  defp extract_usage_from_line(_), do: nil

  defp to_int(n) when is_integer(n) and n >= 0, do: n
  defp to_int(_), do: 0
end
