defmodule CorpusWeb.AppController do
  @moduledoc false

  use CorpusWeb, :controller
  require Logger

  alias Corpus.AppProxy.{Attest, Config, Store}
  alias CorpusWeb.CacheControl

  def config(conn, _params) do
    client_version =
      conn
      |> get_req_header("x-app-version")
      |> List.first()

    gate = Config.gate_status(client_version)

    conn
    |> CacheControl.no_store()
    |> json(%{
      update_required: gate.update_required,
      min_version: gate.min_version,
      update_url: gate.update_url,
      update_message: gate.update_message,
      daily_budget_usd: Float.round(Config.daily_budget_nanodollars() / 1_000_000_000, 2)
    })
  end

  def challenge(conn, _params) do
    {:ok, nonce, expires_at} = Store.issue_challenge()

    conn
    |> CacheControl.no_store()
    |> json(%{challenge: nonce, expires_at: expires_at})
  end

  def register(conn, _params) do
    conn = CacheControl.no_store(conn)

    with {:ok, payload, conn} <- read_json_body(conn),
         {:ok, device_id} <- verify_registration(payload) do
      token = Attest.sign_token(device_id)

      json(conn, %{
        token: token,
        expires_in: Config.token_ttl_seconds(),
        device_id: device_id
      })
    else
      {:error, status, message, conn} ->
        conn |> put_status(status) |> json(%{error: message})

      {:error, reason} ->
        Logger.warning("App Attest register failed: #{inspect(reason)}")
        conn |> put_status(:unauthorized) |> json(%{error: format_auth_error(reason)})
    end
  end

  def token(conn, _params) do
    conn = CacheControl.no_store(conn)

    with {:ok, payload, conn} <- read_json_body(conn),
         {:ok, device_id} <- verify_token_request(payload) do
      token = Attest.sign_token(device_id)

      json(conn, %{
        token: token,
        expires_in: Config.token_ttl_seconds(),
        device_id: device_id
      })
    else
      {:error, status, message, conn} ->
        conn |> put_status(status) |> json(%{error: message})

      {:error, reason} ->
        Logger.warning("App Attest register failed: #{inspect(reason)}")
        conn |> put_status(:unauthorized) |> json(%{error: format_auth_error(reason)})
    end
  end

  def android_register(conn, _params) do
    conn = CacheControl.no_store(conn)

    with {:ok, %{"public_key" => spki_b64, "challenge" => challenge, "signature" => sig_b64},
          conn} <-
           read_json_body(conn),
         true <- is_binary(spki_b64) and is_binary(challenge) and is_binary(sig_b64),
         :ok <- Store.consume_challenge(challenge),
         {:ok, attested} <- Attest.verify_android_registration(spki_b64, challenge, sig_b64),
         :ok <- register_or_verify_existing(attested) do
      json(conn, %{
        token: Attest.sign_token(attested.key_id),
        expires_in: Config.token_ttl_seconds(),
        device_id: attested.key_id
      })
    else
      {:error, status, message, conn} ->
        conn |> put_status(status) |> json(%{error: message})

      {:error, reason} ->
        Logger.warning("App Attest register failed: #{inspect(reason)}")
        conn |> put_status(:unauthorized) |> json(%{error: format_auth_error(reason)})

      _ ->
        conn |> put_status(:unauthorized) |> json(%{error: format_auth_error(:missing_fields)})
    end
  end

  def android_token(conn, _params) do
    conn = CacheControl.no_store(conn)

    with {:ok, %{"device_id" => device_id, "challenge" => challenge, "signature" => sig_b64},
          conn} <-
           read_json_body(conn),
         true <- is_binary(device_id) and is_binary(challenge) and is_binary(sig_b64),
         :ok <- Store.consume_challenge(challenge),
         {:ok, stored_key} <- fetch_stored_key(device_id),
         :ok <- Attest.verify_android_challenge(challenge, sig_b64, stored_key.public_key) do
      json(conn, %{
        token: Attest.sign_token(device_id),
        expires_in: Config.token_ttl_seconds(),
        device_id: device_id
      })
    else
      {:error, status, message, conn} ->
        conn |> put_status(status) |> json(%{error: message})

      {:error, reason} ->
        Logger.warning("App Attest register failed: #{inspect(reason)}")
        conn |> put_status(:unauthorized) |> json(%{error: format_auth_error(reason)})

      _ ->
        conn |> put_status(:unauthorized) |> json(%{error: format_auth_error(:missing_fields)})
    end
  end

  defp register_or_verify_existing(%{key_id: key_id, public_key: pub_key, environment: env}) do
    case Store.register_key(key_id, pub_key, env) do
      :ok -> :ok
      {:error, :already_registered} -> :ok
    end
  end

  def usage(conn, _params) do
    conn = CacheControl.no_store(conn)

    case authenticate_bearer(conn) do
      {:ok, device_id} ->
        json(conn, Store.get_usage(device_id))

      {:error, message} ->
        conn |> put_status(:unauthorized) |> json(%{error: message})
    end
  end

  def preflight(conn, _params) do
    conn
    |> put_resp_header("access-control-allow-methods", "GET, POST, OPTIONS")
    |> put_resp_header(
      "access-control-allow-headers",
      "Content-Type, Authorization, X-App-Version, X-App-Platform"
    )
    |> put_resp_header("access-control-max-age", "86400")
    |> send_resp(:no_content, "")
  end

  def authenticate_bearer(conn) do
    with ["Bearer " <> token] <- get_req_header(conn, "authorization"),
         {:ok, device_id} when is_binary(device_id) <- Attest.verify_token(token) do
      {:ok, device_id}
    else
      _ -> {:error, "Valid app session token is required."}
    end
  end

  defp verify_registration(%{"dev_device_id" => dev_id, "challenge" => challenge})
       when is_binary(dev_id) and is_binary(challenge) do
    if Config.allow_dev_attest?() do
      with :ok <- Store.consume_challenge(challenge) do
        {:ok, "dev:" <> String.slice(dev_id, 0, 128)}
      end
    else
      {:error, :dev_attest_disabled}
    end
  end

  defp verify_registration(%{
         "key_id" => key_id,
         "attestation" => attestation,
         "challenge" => challenge
       })
       when is_binary(key_id) and is_binary(attestation) and is_binary(challenge) do
    with :ok <- Store.consume_challenge(challenge),
         {:ok, attested} <- Attest.verify_attestation(attestation, key_id, challenge),
         :ok <- Store.register_key(attested.key_id, attested.public_key, attested.environment) do
      {:ok, attested.key_id}
    end
  end

  defp verify_registration(_), do: {:error, :missing_fields}

  defp verify_token_request(%{"dev_device_id" => dev_id, "challenge" => challenge})
       when is_binary(dev_id) and is_binary(challenge) do
    if Config.allow_dev_attest?() do
      with :ok <- Store.consume_challenge(challenge) do
        {:ok, "dev:" <> String.slice(dev_id, 0, 128)}
      end
    else
      {:error, :dev_attest_disabled}
    end
  end

  defp verify_token_request(%{
         "key_id" => key_id,
         "assertion" => assertion,
         "client_data" => client_data_b64
       })
       when is_binary(key_id) and is_binary(assertion) and is_binary(client_data_b64) do
    with {:ok, client_data_binary} <- decode_b64(client_data_b64),
         {:ok, %{"challenge" => challenge}} <- Jason.decode(client_data_binary),
         true <- is_binary(challenge),
         :ok <- Store.consume_challenge(challenge),
         {:ok, stored_key} <- fetch_stored_key(key_id),
         {:ok, new_count} <- Attest.verify_assertion(assertion, client_data_binary, stored_key),
         :ok <- Store.advance_sign_count(key_id, new_count) do
      {:ok, key_id}
    else
      false -> {:error, :invalid_client_data}
      {:error, _} = err -> err
      _ -> {:error, :invalid_assertion}
    end
  end

  defp verify_token_request(_), do: {:error, :missing_fields}

  defp fetch_stored_key(key_id) do
    case Store.get_key(key_id) do
      {:ok, key} -> {:ok, key}
      :error -> {:error, :unknown_key}
    end
  end

  defp decode_b64(str) do
    case Base.decode64(str) do
      {:ok, bin} -> {:ok, bin}
      :error -> {:error, :invalid_client_data}
    end
  end

  defp read_json_body(conn) do
    case Plug.Conn.read_body(conn, length: 65_536) do
      {:ok, body, conn} ->
        case Jason.decode(body) do
          {:ok, payload} when is_map(payload) -> {:ok, payload, conn}
          _ -> {:error, :bad_request, "Request body must be valid JSON.", conn}
        end

      {:more, _chunk, conn} ->
        {:error, :request_entity_too_large, "Request body is too large.", conn}

      {:error, _} ->
        {:error, :bad_request, "Could not read request body.", conn}
    end
  end

  defp format_auth_error(:invalid_challenge), do: "Invalid or already used challenge."
  defp format_auth_error(:expired_challenge), do: "Challenge expired. Request a new one."
  defp format_auth_error(:already_registered), do: "This device key is already registered."
  defp format_auth_error(:unknown_key), do: "Device key not recognized. Attest again."
  defp format_auth_error(:replay_detected), do: "Stale assertion counter."
  defp format_auth_error(:dev_attest_disabled), do: "App Attest is required."
  defp format_auth_error(:missing_fields), do: "Missing required attestation fields."
  defp format_auth_error(_), do: "App attestation could not be verified."
end
