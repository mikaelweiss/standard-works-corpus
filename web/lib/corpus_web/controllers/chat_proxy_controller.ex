defmodule CorpusWeb.ChatProxyController do
  @moduledoc false

  use CorpusWeb, :controller

  alias Corpus.AppProxy.{Config, Fireworks, Policy, RateLimit, Store}
  alias CorpusWeb.{AppController, CacheControl, SqlController}

  def completions(conn, _params) do
    conn = CacheControl.no_store(conn)
    client_ip = SqlController.client(conn)

    with :ok <- check_update_gate(conn),
         {:ok, device_id} <- authenticate(conn),
         {:ok, body, conn} <- read_body_capped(conn),
         {:ok, payload} <- decode_json(body),
         {:ok, sanitized} <- Policy.sanitize_request(payload),
         {:ok, _usage} <- check_budget(device_id, client_ip) do
      case RateLimit.run(device_id, fn ->
             Fireworks.stream_chat(conn, sanitized)
           end) do
        {:ok, {:ok, conn, usage}} ->
          {:ok, _updated} =
            Store.record_usage(
              device_id,
              client_ip,
              usage.input_tokens,
              usage.cached_input_tokens,
              usage.output_tokens
            )

          conn

        {:ok, {:error, status, message, conn}} ->
          send_openai_error(conn, status, message, "upstream_error")

        {:deny, message, retry_after} ->
          conn
          |> put_resp_header("retry-after", to_string(retry_after))
          |> send_openai_error(429, message, "rate_limit_exceeded")
      end
    else
      {:upgrade_required, gate} ->
        conn
        |> put_status(426)
        |> json(%{
          error: %{
            message: gate.update_message,
            type: "upgrade_required",
            code: "upgrade_required",
            update_url: gate.update_url,
            min_version: gate.min_version
          }
        })

      {:error, :unauthorized, message} ->
        send_openai_error(conn, 401, message, "authentication_error")

      {:error, :budget_exceeded, reason, usage} ->
        message =
          case reason do
            :device_budget_exceeded ->
              "You have reached today's study allowance ($#{format_usd(usage.limit_usd)}). It resets at midnight UTC."

            :ip_budget_exceeded ->
              "This network has reached today's shared study limit. Please try again after midnight UTC."

            :global_budget_exceeded ->
              "The study assistant has reached its daily capacity. Please try again tomorrow."
          end

        send_openai_error(conn, 429, message, "budget_exceeded", %{usage: usage})

      {:error, status, message, conn} ->
        send_openai_error(conn, status, message, "invalid_request_error")

      {:error, message} when is_binary(message) ->
        send_openai_error(conn, 400, message, "invalid_request_error")
    end
  end

  defp authenticate(conn) do
    case AppController.authenticate_bearer(conn) do
      {:ok, device_id} -> {:ok, device_id}
      {:error, message} -> {:error, :unauthorized, message}
    end
  end

  defp check_update_gate(conn) do
    client_version =
      conn
      |> get_req_header("x-app-version")
      |> List.first()

    gate = Config.gate_status(client_version)

    if gate.update_required do
      {:upgrade_required, gate}
    else
      :ok
    end
  end

  defp check_budget(device_id, client_ip) do
    case Store.check_budget(device_id, client_ip) do
      {:ok, usage} -> {:ok, usage}
      {:deny, reason, usage} -> {:error, :budget_exceeded, reason, usage}
    end
  end

  defp read_body_capped(conn) do
    max_bytes = Config.max_body_bytes()

    case Plug.Conn.read_body(conn, length: max_bytes) do
      {:ok, body, conn} ->
        {:ok, body, conn}

      {:more, _chunk, conn} ->
        {:error, 413, "Request is too large. Start a new chat to continue.", conn}

      {:error, _} ->
        {:error, 400, "Could not read request body.", conn}
    end
  end

  defp decode_json(body) do
    case Jason.decode(body) do
      {:ok, map} when is_map(map) -> {:ok, map}
      _ -> {:error, "Request body must be a JSON object."}
    end
  end

  defp send_openai_error(conn, status, message, code, extra \\ %{}) do
    error =
      Map.merge(
        %{message: message, type: code, code: code},
        extra
      )

    conn
    |> put_status(status)
    |> json(%{error: error})
  end

  defp format_usd(amount), do: :erlang.float_to_binary(amount * 1.0, decimals: 2)
end
