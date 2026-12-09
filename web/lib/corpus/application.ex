defmodule Corpus.Application do
  @moduledoc false

  use Application

  @impl true
  def start(_type, _args) do
    children =
      [
        TwMerge.Cache,
        {Phoenix.PubSub, name: Corpus.PubSub},
        Corpus.Database,
        {Cachex, [name: Corpus.Cache, hooks: Corpus.Cache.hooks()]},
        {Corpus.RateLimit, clean_period: :timer.minutes(1)},
        {Registry, keys: :duplicate, name: Corpus.RateLimit.Running},
        Corpus.AppProxy.Store
      ] ++
        Corpus.AppProxy.RateLimit.child_specs() ++
        CorpusWeb.Status.child_specs() ++ [CorpusWeb.Endpoint]

    Supervisor.start_link(children, strategy: :one_for_one, name: Corpus.Supervisor)
  end

  @impl true
  def config_change(changed, _new, removed) do
    CorpusWeb.Endpoint.config_change(changed, removed)
    :ok
  end
end
