import Config

config :corpus, :status_token, System.get_env("STATUS_TOKEN")

if System.get_env("PHX_SERVER") do
  config :corpus, CorpusWeb.Endpoint, server: true
end

config :corpus, CorpusWeb.Endpoint,
  http: [port: String.to_integer(System.get_env("PORT", "4000"))]

config :corpus, :github_token, System.get_env("GITHUB_TOKEN")

if data_dir = System.get_env("DATA_DIR") do
  config :corpus, :data_dir, data_dir
end

env_bool = fn name, default ->
  case System.get_env(name) do
    nil -> default
    val -> String.downcase(val) in ["1", "true", "yes"]
  end
end

env_int = fn name, default ->
  case System.get_env(name) do
    nil ->
      default

    val ->
      case Integer.parse(val) do
        {n, ""} -> n
        _ -> default
      end
  end
end

existing_proxy = Application.get_env(:corpus, :app_proxy, [])

proxy_overrides =
  [
    openrouter_api_key: System.get_env("OPENROUTER_API_KEY"),
    openrouter_base_url: System.get_env("OPENROUTER_BASE_URL"),
    apple_team_id: System.get_env("APPLE_TEAM_ID"),
    bundle_id: System.get_env("APP_BUNDLE_ID"),
    daily_budget_cents: env_int.("CHAT_DAILY_BUDGET_CENTS", nil),
    ip_daily_budget_cents: env_int.("CHAT_IP_DAILY_BUDGET_CENTS", nil),
    global_daily_budget_cents: env_int.("CHAT_GLOBAL_DAILY_BUDGET_CENTS", nil)
  ]
  |> Enum.reject(fn {_k, v} -> is_nil(v) end)
  |> then(fn list ->
    list
    |> then(fn l ->
      if System.get_env("APP_ATTEST_ALLOW_DEV"),
        do: Keyword.put(l, :allow_dev_attest, env_bool.("APP_ATTEST_ALLOW_DEV", false)),
        else: l
    end)
    |> then(fn l ->
      if System.get_env("APP_ATTEST_ALLOW_SANDBOX"),
        do: Keyword.put(l, :allow_sandbox_attest, env_bool.("APP_ATTEST_ALLOW_SANDBOX", true)),
        else: l
    end)
  end)

if proxy_overrides != [] do
  config :corpus, :app_proxy, Keyword.merge(existing_proxy, proxy_overrides)
end

gate_overrides =
  [
    require_update:
      if(System.get_env("APP_REQUIRE_UPDATE"),
        do: env_bool.("APP_REQUIRE_UPDATE", false),
        else: nil
      ),
    min_version: System.get_env("APP_MIN_VERSION"),
    update_url: System.get_env("APP_UPDATE_URL"),
    update_message: System.get_env("APP_UPDATE_MESSAGE")
  ]
  |> Enum.reject(fn {_k, v} -> is_nil(v) end)

if gate_overrides != [] do
  existing_gate = Application.get_env(:corpus, :app_gate, [])
  config :corpus, :app_gate, Keyword.merge(existing_gate, gate_overrides)
end

if config_env() == :prod do
  config :corpus, CorpusWeb.Endpoint,
    url: [host: System.fetch_env!("PHX_HOST"), port: 443, scheme: "https"],
    secret_key_base: System.fetch_env!("SECRET_KEY_BASE"),
    http: [ip: {127, 0, 0, 1}]
end
