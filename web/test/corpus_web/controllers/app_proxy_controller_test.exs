defmodule CorpusWeb.AppProxyControllerTest do
  use CorpusWeb.ConnCase, async: false

  alias Corpus.AppProxy.Store

  setup do
    prev_gate = Application.get_env(:corpus, :app_gate)
    prev_proxy = Application.get_env(:corpus, :app_proxy)

    on_exit(fn ->
      if prev_gate,
        do: Application.put_env(:corpus, :app_gate, prev_gate),
        else: Application.delete_env(:corpus, :app_gate)

      if prev_proxy,
        do: Application.put_env(:corpus, :app_proxy, prev_proxy),
        else: Application.delete_env(:corpus, :app_proxy)
    end)

    :ok
  end

  defp api_conn(conn), do: %{conn | host: "api.localhost"}

  defp register_dev_device(conn, dev_id) do
    c1 = api_conn(conn) |> post("/v1/app/attest/challenge")
    %{"challenge" => challenge} = json_response(c1, 200)

    c2 =
      api_conn(conn)
      |> put_req_header("content-type", "application/json")
      |> post(
        "/v1/app/attest/register",
        Jason.encode!(%{dev_device_id: dev_id, challenge: challenge})
      )

    %{"token" => token, "device_id" => device_id} = json_response(c2, 200)
    {token, device_id}
  end

  test "GET /v1/app/config respects require_update flag and min_version", %{conn: conn} do
    Application.put_env(:corpus, :app_gate, require_update: false, min_version: "1.2.0")

    resp =
      conn
      |> api_conn()
      |> put_req_header("x-app-version", "1.2.0")
      |> get("/v1/app/config")
      |> json_response(200)

    assert resp["update_required"] == false
    assert resp["daily_budget_usd"] == 0.25

    older =
      conn
      |> api_conn()
      |> put_req_header("x-app-version", "1.1.0")
      |> get("/v1/app/config")
      |> json_response(200)

    assert older["update_required"] == true

    Application.put_env(:corpus, :app_gate, require_update: true, min_version: "1.0.0")

    forced =
      conn
      |> api_conn()
      |> put_req_header("x-app-version", "9.9.9")
      |> get("/v1/app/config")
      |> json_response(200)

    assert forced["update_required"] == true
  end

  test "POST /v1/responses returns 426 when update flag is enabled", %{conn: conn} do
    Application.put_env(:corpus, :app_gate,
      require_update: true,
      update_url: "https://apps.apple.com/app/test",
      update_message: "Update required."
    )

    resp =
      conn
      |> api_conn()
      |> put_req_header("x-app-version", "1.0.0")
      |> put_req_header("content-type", "application/json")
      |> post(
        "/v1/responses",
        Jason.encode!(%{input: [%{type: "message", role: "user", content: "Hi"}]})
      )
      |> json_response(426)

    assert resp["error"]["code"] == "upgrade_required"
    assert resp["error"]["update_url"] == "https://apps.apple.com/app/test"
  end

  test "streams the reply from OpenRouter, charges its reported cost, and enforces $0.25/day budget",
       %{conn: conn} do
    dev_id = "sim-#{System.unique_integer([:positive])}"
    {token, device_id} = register_dev_device(conn, dev_id)

    completed = %{
      type: "response.completed",
      response: %{
        id: "resp_1",
        status: "completed",
        usage: %{
          input_tokens: 10_000,
          input_tokens_details: %{cached_tokens: 4_000},
          output_tokens: 2_000,
          cost: 0.00164
        }
      }
    }

    sse =
      Enum.map_join(
        [
          %{type: "response.created", response: %{id: "resp_1", status: "in_progress"}},
          %{type: "response.output_text.delta", item_id: "msg_1", delta: "In the beginning"},
          completed
        ],
        fn event -> "event: #{event.type}\ndata: #{Jason.encode!(event)}\n\n" end
      )

    Req.Test.stub(Corpus.AppProxy.OpenRouter, fn req_conn ->
      {:ok, raw_body, req_conn} = Plug.Conn.read_body(req_conn)
      decoded = Jason.decode!(raw_body)
      assert req_conn.request_path =~ ~r{/responses$}
      assert decoded["model"] == "anthropic/claude-haiku-5.5"
      assert decoded["provider"] == %{"only" => ["amazon-bedrock"], "allow_fallbacks" => false}
      assert decoded["stream"] == true
      assert decoded["store"] == false
      assert decoded["reasoning"] == %{"effort" => "high"}
      assert decoded["instructions"] =~ "Standard Works Corpus study assistant"

      req_conn
      |> Plug.Conn.put_resp_content_type("text/event-stream")
      |> Plug.Conn.send_resp(200, sse)
    end)

    chat_conn =
      conn
      |> api_conn()
      |> put_req_header("authorization", "Bearer " <> token)
      |> put_req_header("x-app-version", "1.0.0")
      |> put_req_header("content-type", "application/json")
      |> post(
        "/v1/responses",
        Jason.encode!(%{
          model: "hacked-model",
          reasoning: %{effort: "high"},
          input: [%{type: "message", role: "user", content: "Quote Genesis 1:1"}]
        })
      )

    assert chat_conn.status == 200
    assert chat_conn.resp_body =~ "In the beginning"

    usage =
      conn
      |> api_conn()
      |> put_req_header("authorization", "Bearer " <> token)
      |> get("/v1/app/usage")
      |> json_response(200)

    assert usage["used_nanodollars"] == 1_640_000
    assert usage["limit_usd"] == 0.25
    assert usage["request_count"] == 1

    {:ok, _} =
      Store.record_usage(device_id, "127.0.0.1", %{
        input_tokens: 0,
        cached_input_tokens: 0,
        output_tokens: 0,
        cost_nanodollars: 250_000_000
      })

    blocked =
      conn
      |> api_conn()
      |> put_req_header("authorization", "Bearer " <> token)
      |> put_req_header("x-app-version", "1.0.0")
      |> put_req_header("content-type", "application/json")
      |> post(
        "/v1/responses",
        Jason.encode!(%{input: [%{type: "message", role: "user", content: "More verses"}]})
      )
      |> json_response(429)

    assert blocked["error"]["code"] == "budget_exceeded"
  end

  test "rejects unauthenticated requests to chat proxy and usage endpoint", %{conn: conn} do
    c1 =
      conn
      |> api_conn()
      |> get("/v1/app/usage")
      |> json_response(401)

    assert is_binary(c1["error"])

    c2 =
      conn
      |> api_conn()
      |> put_req_header("content-type", "application/json")
      |> post(
        "/v1/responses",
        Jason.encode!(%{input: [%{type: "message", role: "user", content: "Hi"}]})
      )
      |> json_response(401)

    assert c2["error"]["code"] == "authentication_error"
  end

  test "Android P-256 device registration and token refresh work end to end", %{conn: conn} do
    dir = Path.join(System.tmp_dir!(), "swc_android_#{System.unique_integer([:positive])}")
    File.mkdir_p!(dir)
    key = Path.join(dir, "key.pem")
    pub_der = Path.join(dir, "pub.der")

    {_, 0} =
      System.cmd("openssl", ["ecparam", "-name", "prime256v1", "-genkey", "-noout", "-out", key],
        stderr_to_stdout: true
      )

    {_, 0} =
      System.cmd("openssl", ["pkey", "-in", key, "-pubout", "-outform", "DER", "-out", pub_der],
        stderr_to_stdout: true
      )

    spki_b64 = pub_der |> File.read!() |> Base.encode64()

    sign = fn msg ->
      msg_path = Path.join(dir, "m_#{System.unique_integer([:positive])}.bin")
      sig_path = Path.join(dir, "s_#{System.unique_integer([:positive])}.der")
      File.write!(msg_path, msg)

      {_, 0} =
        System.cmd("openssl", ["dgst", "-sha256", "-sign", key, "-out", sig_path, msg_path],
          stderr_to_stdout: true
        )

      sig_path |> File.read!() |> Base.encode64()
    end

    %{"challenge" => ch1} =
      conn |> api_conn() |> post("/v1/app/attest/challenge") |> json_response(200)

    reg =
      conn
      |> api_conn()
      |> put_req_header("content-type", "application/json")
      |> post(
        "/v1/app/android/register",
        Jason.encode!(%{public_key: spki_b64, challenge: ch1, signature: sign.(ch1)})
      )
      |> json_response(200)

    assert String.starts_with?(reg["device_id"], "android:")
    assert is_binary(reg["token"])

    %{"challenge" => ch2} =
      conn |> api_conn() |> post("/v1/app/attest/challenge") |> json_response(200)

    refreshed =
      conn
      |> api_conn()
      |> put_req_header("content-type", "application/json")
      |> post(
        "/v1/app/android/token",
        Jason.encode!(%{device_id: reg["device_id"], challenge: ch2, signature: sign.(ch2)})
      )
      |> json_response(200)

    assert refreshed["device_id"] == reg["device_id"]

    usage =
      conn
      |> api_conn()
      |> put_req_header("authorization", "Bearer " <> refreshed["token"])
      |> get("/v1/app/usage")
      |> json_response(200)

    assert usage["limit_usd"] == 0.25
  end
end
