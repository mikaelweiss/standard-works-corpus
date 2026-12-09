defmodule CorpusWeb.Mcp.Urls do
  @moduledoc """
  Public URLs and client install links for the Standard Works Corpus MCP server.
  """

  @connector_name "Standard Works Corpus"

  def connector_name, do: @connector_name

  @doc "Canonical website URL."
  def site_url, do: CorpusWeb.Endpoint.url()

  @doc "Remote MCP endpoint URL on the API host."
  def public_url, do: CorpusWeb.api_url("/mcp")

  @doc "Icons advertised in MCP `serverInfo.icons` (2025-11-25 spec)."
  def icons do
    base = site_url()

    [
      %{
        src: base <> "/icon-512.png",
        mimeType: "image/png",
        sizes: ["512x512"]
      },
      %{
        src: base <> "/favicon.svg",
        mimeType: "image/svg+xml",
        sizes: ["any"]
      }
    ]
  end

  @doc """
  Claude install link: opens the custom connector modal prefilled with
  Standard Works Corpus and its remote MCP URL.
  """
  def claude_install_url do
    query =
      URI.encode_query(
        [
          modal: "add-custom-connector",
          connectorName: @connector_name,
          connectorUrl: public_url()
        ],
        :rfc3986
      )

    "https://claude.ai/customize/connectors?" <> query
  end

  @doc "Grok Bot prompt link prefilled to add Standard Works Corpus."
  def grok_bot_install_url do
    query = URI.encode_query([text: grok_bot_prompt()], :rfc3986)
    "https://cursor.com/grok-bot/link/v1/prompt?" <> query
  end

  @doc "The prompt sent to Grok Bot when the install link opens."
  def grok_bot_prompt do
    "Add a custom connector named #{@connector_name} with the Remote HTTPS server URL " <>
      public_url()
  end

  @doc "Where Grok adds custom MCP connectors."
  def grok_connectors_url, do: "https://grok.com/connectors"

  @doc "Where ChatGPT adds custom MCP servers."
  def chatgpt_plugins_url, do: "https://chatgpt.com/plugins"
end
