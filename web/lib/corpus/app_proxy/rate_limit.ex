defmodule Corpus.AppProxy.RateLimit do
  @moduledoc false

  use Hammer, backend: :ets

  alias Corpus.AppProxy.Config

  @running Corpus.AppProxy.RateLimit.Running

  def child_specs do
    [
      {__MODULE__, clean_period: :timer.minutes(1)},
      {Registry, keys: :duplicate, name: @running}
    ]
  end

  def run(device_id, fun) do
    with :ok <- per_minute(device_id) do
      {:ok, _} = Registry.register(@running, device_id, nil)

      try do
        if length(Registry.lookup(@running, device_id)) > Config.max_concurrent() do
          {:deny, "Too many chat requests at once. Wait for the current reply to finish.", 5}
        else
          {:ok, fun.()}
        end
      after
        Registry.unregister(@running, device_id)
      end
    end
  end

  def share(device_id) do
    case hit("share:" <> device_id, :timer.minutes(1), Config.shares_per_minute()) do
      {:allow, _count} -> :ok
      {:deny, ms} -> {:deny, "Too many shares. Try again in #{div(ms, 1000) + 1} seconds."}
    end
  end

  defp per_minute(device_id) do
    case hit("chat:" <> device_id, :timer.minutes(1), Config.requests_per_minute()) do
      {:allow, _count} ->
        :ok

      {:deny, ms} ->
        seconds = div(ms, 1000) + 1
        {:deny, "Too many messages. Try again in #{seconds} seconds.", seconds}
    end
  end
end
