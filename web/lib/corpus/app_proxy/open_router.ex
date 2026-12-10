defmodule Corpus.AppProxy.OpenRouter do
  @moduledoc false

  require Logger

  alias Corpus.AppProxy.{Config, Policy}

  @finished_events ~w(response.completed response.incomplete response.failed)

  @doc """
  Streams a sanitized Responses request to OpenRouter, forwarding SSE chunks
  directly onto `conn`. Returns `{:ok, conn, usage}` or `{:error, status, message, conn}`.
  """
  def stream_response(conn, sanitized_payload) do
    api_key = Config.openrouter_api_key()

    if not is_binary(api_key) or api_key == "" do
      {:error, 503, "Chat service is not configured yet.", conn}
    else
      url = String.trim_trailing(Config.openrouter_base_url(), "/") <> "/responses"

      acc = %{
        conn: conn,
        started?: false,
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
            {"accept", "text/event-stream"},
            {"x-title", "Standard Works Corpus"}
          ],
          json: sanitized_payload,
          receive_timeout: 180_000,
          retry: false,
          into: fn {:data, chunk}, {req, resp} ->
            state = Req.Response.get_private(resp, :proxy_state, acc)
            {action, next_state} = handle_chunk(chunk, resp.status, state)
            {action, {req, Req.Response.put_private(resp, :proxy_state, next_state)}}
          end
        ] ++ Config.openrouter_req_options()

      case Req.request(req_opts) do
        {:ok, resp} ->
          state = Req.Response.get_private(resp, :proxy_state, acc)
          finalize_stream(resp.status, state, sanitized_payload)

        {:error, reason} ->
          Logger.error("OpenRouter request failed: #{inspect(reason)}")
          {:error, 502, "Could not reach the language model. Please try again.", conn}
      end
    end
  end

  defp handle_chunk(chunk, status, state) when status in 200..299 do
    state = ensure_chunked_started(state)
    {sse_buffer, usage} = scan_sse_usage(state.sse_buffer <> chunk, state.usage)

    state = %{
      state
      | sse_buffer: sse_buffer,
        usage: usage,
        output_bytes: state.output_bytes + byte_size(chunk)
    }

    case Plug.Conn.chunk(state.conn, chunk) do
      {:ok, conn} -> {:cont, %{state | conn: conn}}
      {:error, _reason} -> {:halt, state}
    end
  end

  defp handle_chunk(chunk, status, state) do
    error_body =
      if byte_size(state.error_body) < 4_096,
        do: state.error_body <> chunk,
        else: state.error_body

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
      state.usage ||
        estimated_usage(Policy.estimate_prompt_tokens(sanitized_payload), state.output_bytes)

    conn = if state.started?, do: state.conn, else: ensure_chunked_started(state).conn
    {:ok, conn, usage}
  end

  defp finalize_stream(status, state, _sanitized_payload) do
    Logger.warning("OpenRouter error #{status}: #{String.slice(state.error_body, 0, 500)}")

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

  # A client that disconnects early never sees the final usage, so charge a byte-based estimate.
  defp estimated_usage(input_tokens, output_bytes) do
    output_tokens = max(div(output_bytes, 4), 1)

    %{
      input_tokens: input_tokens,
      cached_input_tokens: 0,
      output_tokens: output_tokens,
      cost_nanodollars: Config.cost_nanodollars(input_tokens, 0, output_tokens)
    }
  end

  defp scan_sse_usage(buffer, current_usage) do
    {complete_lines, [remainder]} = buffer |> String.split("\n") |> Enum.split(-1)

    usage =
      Enum.reduce(complete_lines, current_usage, fn line, acc ->
        usage_from_line(String.trim(line)) || acc
      end)

    {remainder, usage}
  end

  defp usage_from_line("data: " <> json) do
    with {:ok, %{"type" => type, "response" => %{"usage" => %{} = usage}}}
         when type in @finished_events <-
           Jason.decode(json) do
      input = to_int(usage["input_tokens"])
      cached = to_int(get_in(usage, ["input_tokens_details", "cached_tokens"]))
      output = to_int(usage["output_tokens"])

      cost =
        case usage["cost"] do
          usd when is_number(usd) and usd >= 0 -> round(usd * 1_000_000_000)
          _ -> Config.cost_nanodollars(input, cached, output)
        end

      %{
        input_tokens: input,
        cached_input_tokens: cached,
        output_tokens: output,
        cost_nanodollars: cost
      }
    else
      _ -> nil
    end
  end

  defp usage_from_line(_), do: nil

  defp to_int(n) when is_integer(n) and n >= 0, do: n
  defp to_int(_), do: 0
end
