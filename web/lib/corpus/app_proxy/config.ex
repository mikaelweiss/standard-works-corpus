defmodule Corpus.AppProxy.Config do
  @moduledoc false

  @default_model "anthropic/claude-haiku-5.5"
  @default_provider "amazon-bedrock"
  @default_openrouter_url "https://openrouter.ai/api/v1"
  @default_team_id "976SMHMA6R"
  @default_bundle_id "org.weisssolutions.swc"
  @default_update_url "https://apps.apple.com/app/standard-works-corpus"
  @default_update_message "Please update Standard Works Corpus to continue studying."

  # Haiku 5.5 on Amazon Bedrock, in nanodollars per token. OpenRouter reports the exact cost of
  # each reply, so these only price replies cut off before that report arrives.
  # Prompts over 100k tokens cost 5x.
  @uncached_input_nanodollars_per_token 100
  @cached_input_nanodollars_per_token 10
  @output_nanodollars_per_token 500
  @long_prompt_tokens 100_000
  @long_prompt_multiplier 5

  def proxy_config, do: Application.get_env(:corpus, :app_proxy, [])
  def gate_config, do: Application.get_env(:corpus, :app_gate, [])

  def openrouter_api_key, do: Keyword.get(proxy_config(), :openrouter_api_key)

  def openrouter_base_url,
    do: Keyword.get(proxy_config(), :openrouter_base_url, @default_openrouter_url)

  def openrouter_req_options, do: Keyword.get(proxy_config(), :openrouter_req_options, [])
  def model, do: Keyword.get(proxy_config(), :model, @default_model)
  def provider, do: Keyword.get(proxy_config(), :provider, @default_provider)
  def apple_team_id, do: Keyword.get(proxy_config(), :apple_team_id, @default_team_id)
  def bundle_id, do: Keyword.get(proxy_config(), :bundle_id, @default_bundle_id)
  def app_id, do: "#{apple_team_id()}.#{bundle_id()}"

  def allow_dev_attest?, do: Keyword.get(proxy_config(), :allow_dev_attest, false)
  def allow_sandbox_attest?, do: Keyword.get(proxy_config(), :allow_sandbox_attest, true)

  def daily_budget_nanodollars do
    cents = Keyword.get(proxy_config(), :daily_budget_cents, 25)
    cents * 10_000_000
  end

  def ip_daily_budget_nanodollars do
    cents = Keyword.get(proxy_config(), :ip_daily_budget_cents, 150)
    cents * 10_000_000
  end

  def global_daily_budget_nanodollars do
    cents = Keyword.get(proxy_config(), :global_daily_budget_cents, 5_000)
    cents * 10_000_000
  end

  def requests_per_minute, do: Keyword.get(proxy_config(), :requests_per_minute, 12)
  def max_concurrent, do: Keyword.get(proxy_config(), :max_concurrent, 2)
  def max_output_tokens, do: Keyword.get(proxy_config(), :max_output_tokens, 16_000)
  def max_input_items, do: Keyword.get(proxy_config(), :max_input_items, 200)
  def max_body_bytes, do: Keyword.get(proxy_config(), :max_body_bytes, 393_216)
  def max_shares_per_device, do: Keyword.get(proxy_config(), :max_shares_per_device, 500)
  def shares_per_minute, do: Keyword.get(proxy_config(), :shares_per_minute, 20)
  def token_ttl_seconds, do: Keyword.get(proxy_config(), :token_ttl_seconds, 3_600)

  def db_path do
    case Keyword.get(proxy_config(), :db_path) do
      nil -> Path.join(Application.fetch_env!(:corpus, :data_dir), "app_proxy.db")
      path -> path
    end
  end

  def cost_nanodollars(input_tokens, cached_input_tokens, output_tokens) do
    cached = min(max(cached_input_tokens, 0), max(input_tokens, 0))
    uncached = max(input_tokens - cached, 0)
    output = max(output_tokens, 0)
    multiplier = if input_tokens > @long_prompt_tokens, do: @long_prompt_multiplier, else: 1

    (uncached * @uncached_input_nanodollars_per_token +
       cached * @cached_input_nanodollars_per_token +
       output * @output_nanodollars_per_token) * multiplier
  end

  def gate_status(client_version) do
    gate = gate_config()
    force_update = Keyword.get(gate, :require_update, false)
    min_version = Keyword.get(gate, :min_version, "1.0.0")
    update_url = Keyword.get(gate, :update_url, @default_update_url)
    update_message = Keyword.get(gate, :update_message, @default_update_message)

    version_too_old =
      is_binary(client_version) and client_version != "" and
        compare_versions(client_version, min_version) == :lt

    %{
      update_required: force_update or version_too_old,
      min_version: min_version,
      update_url: update_url,
      update_message: update_message
    }
  end

  def compare_versions(a, b) do
    a_parts = parse_version(a)
    b_parts = parse_version(b)
    max_len = max(length(a_parts), length(b_parts))
    a_padded = a_parts ++ List.duplicate(0, max_len - length(a_parts))
    b_padded = b_parts ++ List.duplicate(0, max_len - length(b_parts))

    cond do
      a_padded < b_padded -> :lt
      a_padded > b_padded -> :gt
      true -> :eq
    end
  end

  defp parse_version(str) do
    str
    |> String.split(".")
    |> Enum.map(fn part ->
      case Integer.parse(part) do
        {n, _} -> n
        :error -> 0
      end
    end)
  end
end
