defmodule CorpusWeb.Router do
  use CorpusWeb, :router

  forward "/_status", CorpusWeb.Status

  pipeline :browser do
    plug :accepts, ["html"]
    plug :fetch_session
    plug :put_root_layout, html: {CorpusWeb.Layouts, :root}
    plug :protect_from_forgery
    plug :put_secure_browser_headers
  end

  pipeline :api do
    plug :fetch_query_params
    plug :allow_any_origin
  end

  scope "/", CorpusWeb, host: "api." do
    pipe_through :api

    post "/mcp", McpController, :post
    options "/mcp", McpController, :preflight
    get "/mcp", McpController, :method_not_allowed
    delete "/mcp", McpController, :method_not_allowed

    get "/v1/app/config", AppController, :config
    post "/v1/app/attest/challenge", AppController, :challenge
    post "/v1/app/attest/register", AppController, :register
    post "/v1/app/attest/token", AppController, :token
    post "/v1/app/android/register", AppController, :android_register
    post "/v1/app/android/token", AppController, :android_token
    get "/v1/app/usage", AppController, :usage
    post "/v1/responses", ChatProxyController, :responses
    options "/v1/app/*path", AppController, :preflight
    options "/v1/responses", AppController, :preflight
    get "/v1/shares/chats/:id", ShareController, :chat_access
    put "/v1/shares/chats/:id", ShareController, :put_chat
    delete "/v1/shares/chats/:id", ShareController, :delete_chat
    put "/v1/shares/artifacts/:id", ShareController, :put_artifact

    get "/", GuideController, :index
    get "/:version", GuideController, :show
    get "/:version/sql", SqlController, :run
  end

  scope "/", CorpusWeb do
    pipe_through :browser

    live "/", HomeLive
    live "/build", BuildLive
    live "/examples", ExamplesLive
    live "/examples/:slug", ExampleLive
    live "/read", ReadLive
    live "/read/:edition/:book/:chapter", ChapterLive
    live "/entities/:id", EntityLive
    get "/share/:id", ShareController, :show
    get "/terms", LegalController, :terms
    get "/privacy", LegalController, :privacy

    live_session :data, session: {CorpusWeb.DataLive, :session, []} do
      live "/data", DataLive, :table
      live "/data/:table", DataLive, :table
      live "/sql", DataLive, :sql
    end
  end

  defp allow_any_origin(conn, _opts),
    do: put_resp_header(conn, "access-control-allow-origin", "*")
end
