defmodule CorpusWeb.AgentComponents do
  @moduledoc """
  Homepage section for adding Standard Works Corpus as a remote MCP server in
  Claude, Grok Bot, Grok, ChatGPT, and other MCP-compatible assistants.
  """

  use CorpusWeb, :html

  import SaladUI.Card
  import SaladUI.Helpers, only: [button_variant: 1]

  alias CorpusWeb.Mcp.Urls

  attr :id, :string, default: "connect-agent"

  def connect_agent(assigns) do
    assigns =
      assign(assigns,
        claude_url: Urls.claude_install_url(),
        grok_bot_url: Urls.grok_bot_install_url(),
        grok_url: Urls.grok_connectors_url(),
        chatgpt_url: Urls.chatgpt_plugins_url(),
        mcp_url: Urls.public_url()
      )

    ~H"""
    <section id={@id} class="border-t">
      <div class="mx-auto max-w-5xl px-6 py-20">
        <h2 class="font-serif text-3xl font-semibold">Connect your agent</h2>
        <p class="mt-4 max-w-2xl text-lg text-muted-foreground">
          Give Claude, ChatGPT, Grok, or any MCP assistant direct access to exact verses, quote
          search, cross-references, Hebrew and Greek alignments, and study notes. Public and
          read-only, with no sign-in required.
        </p>

        <div class="mt-10 grid gap-4 sm:grid-cols-2">
          <.card class="flex h-full flex-col">
            <.card_header>
              <.card_title class="font-serif text-xl">Claude</.card_title>
            </.card_header>
            <.card_content class="flex-1 space-y-4">
              <a
                id={"#{@id}-claude"}
                href={@claude_url}
                target="_blank"
                rel="noopener noreferrer"
                class={button_variant(%{size: "sm"})}
              >
                Add to Claude
              </a>
              <p class="text-sm leading-relaxed text-muted-foreground">
                Opens Claude with Standard Works Corpus and its server URL filled in. Choose Add,
                and it works on every Claude plan and device.
              </p>
            </.card_content>
          </.card>

          <.card class="flex h-full flex-col">
            <.card_header>
              <.card_title class="font-serif text-xl">Grok Bot</.card_title>
            </.card_header>
            <.card_content class="flex-1 space-y-4">
              <a
                id={"#{@id}-grok-bot"}
                href={@grok_bot_url}
                target="_blank"
                rel="noopener noreferrer"
                class={button_variant(%{size: "sm"})}
              >
                Add to Grok Bot
              </a>
              <p class="text-sm leading-relaxed text-muted-foreground">
                Opens Grok Bot with a ready-to-send prompt asking your Bot to add Standard Works
                Corpus by URL.
              </p>
            </.card_content>
          </.card>

          <.card class="flex h-full flex-col">
            <.card_header>
              <.card_title class="font-serif text-xl">Grok</.card_title>
            </.card_header>
            <.card_content class="flex-1 space-y-4">
              <a
                id={"#{@id}-grok"}
                href={@grok_url}
                target="_blank"
                rel="noopener noreferrer"
                class={button_variant(%{variant: "outline", size: "sm"})}
              >
                Open Grok
              </a>
              <ol class="list-decimal space-y-1 pl-5 text-sm text-muted-foreground">
                <li>Choose New Connector, then Custom.</li>
                <li>Name it Standard Works Corpus and paste the server URL below.</li>
              </ol>
            </.card_content>
          </.card>

          <.card class="flex h-full flex-col">
            <.card_header>
              <.card_title class="font-serif text-xl">ChatGPT</.card_title>
            </.card_header>
            <.card_content class="flex-1 space-y-4">
              <a
                id={"#{@id}-chatgpt"}
                href={@chatgpt_url}
                target="_blank"
                rel="noopener noreferrer"
                class={button_variant(%{variant: "outline", size: "sm"})}
              >
                Open ChatGPT
              </a>
              <ol class="list-decimal space-y-1 pl-5 text-sm text-muted-foreground">
                <li>In Settings &gt; Security and login, turn on Developer mode.</li>
                <li>Open Plugins, choose the plus button, and paste the server URL below.</li>
              </ol>
            </.card_content>
          </.card>
        </div>

        <div class="mt-4 rounded-xl border bg-card p-6">
          <div class="flex flex-col gap-3 sm:flex-row sm:items-center sm:justify-between">
            <div class="min-w-0 flex-1">
              <p class="text-xs font-medium uppercase tracking-wide text-muted-foreground">
                MCP Server URL
              </p>
              <code
                id={"#{@id}-url"}
                class="mt-1.5 block overflow-x-auto rounded-md bg-muted/60 px-3 py-2 font-mono text-sm text-foreground select-all"
              >
                {@mcp_url}
              </code>
            </div>
            <button
              id={"#{@id}-copy"}
              type="button"
              data-copy-link={@mcp_url}
              data-copied-label="Copied"
              class={button_variant(%{variant: "outline", size: "sm"}) <> " shrink-0 sm:mt-5"}
            >
              Copy URL
            </button>
          </div>
          <p class="mt-3 text-sm text-muted-foreground">
            Works with Cursor, Claude Code, Codex, and any assistant that supports remote MCP
            servers.
          </p>
        </div>
      </div>
    </section>
    """
  end
end
