defmodule CorpusWeb.LegalHTML do
  @moduledoc false

  use CorpusWeb, :html

  @effective "December 9, 2026"
  @contact "support@weisssolutions.org"

  slot :inner_block, required: true
  attr :title, :string, required: true

  defp page(assigns) do
    assigns = assign(assigns, effective: @effective, contact: @contact)

    ~H"""
    <Layouts.app>
      <article class="prose prose-stone mx-auto max-w-3xl px-6 py-16 dark:prose-invert">
        <h1 class="font-serif">{@title}</h1>
        <p class="text-muted-foreground">Effective {@effective}</p>
        {render_slot(@inner_block)}
        <h2>Contact</h2>
        <p>
          Weiss Solutions LLC runs Standard Works Corpus. Email
          <a href={"mailto:#{@contact}"}>{@contact}</a>
          with any question about these terms or your data.
        </p>
      </article>
    </Layouts.app>
    """
  end

  def terms(assigns) do
    ~H"""
    <.page title="Terms of Service">
      <p>
        These terms cover the Standard Works Corpus website at standardworkscorpus.org, its API and
        MCP server at api.standardworkscorpus.org, and the Standard Works Corpus apps for iPhone, iPad,
        Mac, and Android. Using any of them means you accept these terms.
      </p>

      <h2>The data and code</h2>
      <p>
        The corpus data is licensed under
        <a href={"#{Layouts.repository()}/blob/main/LICENSE-DATA.txt"}>CC BY 4.0</a>
        and the code under <a href={"#{Layouts.repository()}/blob/main/LICENSE.md"}>Apache 2.0</a>.
        Those licenses, and the <a href={"#{Layouts.repository()}/blob/main/CREDITS.md"}>credits</a>
        for each source, govern how you can reuse them. These terms cover using the services we run.
      </p>

      <h2>Not affiliated</h2>
      <p>
        Standard Works Corpus is an independent project. It is not made, sponsored, or endorsed by
        The Church of Jesus Christ of Latter-day Saints.
      </p>

      <h2>The study assistant</h2>
      <p>
        The apps include an AI study assistant. Its answers come from a language model and can be
        wrong, even when it quotes or cites scripture. Check what it says against the text. It is a
        study tool, not a religious authority, and not professional advice of any kind.
      </p>
      <p>
        Each device gets a free daily allowance. We can change the allowance, the model, or the
        features at any time, and we can limit or stop service to a device or network that abuses it.
      </p>

      <h2>Acceptable use</h2>
      <p>Don't:</p>
      <ul>
        <li>use the assistant for anything unrelated to studying scripture</li>
        <li>get around the allowance, rate limits, or device checks</li>
        <li>call the chat service from anything but the official apps</li>
        <li>overload the website, API, or MCP server</li>
        <li>share links to content that is illegal or that harasses anyone</li>
      </ul>

      <h2>Shared links</h2>
      <p>
        When you share a chat or artifact, anyone with the link can see it. You are responsible for
        what you share. You can turn a link off at any time from the app. We can remove shared
        content that breaks these terms.
      </p>

      <h2>No warranty</h2>
      <p>
        The services are provided as they are, without warranties of any kind, including accuracy,
        availability, or fitness for a particular purpose. To the extent the law allows, Weiss
        Solutions LLC is not liable for any damages that come from using them. Some places don't
        allow these limits, so they may not all apply to you.
      </p>

      <h2>Changes</h2>
      <p>
        We may update these terms. The date at the top shows when they last changed. Using the
        services after a change means you accept the new terms.
      </p>
    </.page>
    """
  end

  def privacy(assigns) do
    ~H"""
    <.page title="Privacy Policy">
      <p>
        This policy covers the Standard Works Corpus website, its API and MCP server, and the
        Standard Works Corpus apps. There are no accounts, no ads, and no tracking.
      </p>

      <h2>The website, API, and MCP server</h2>
      <p>
        The site sets one cookie, which it needs for its pages to work. It uses no analytics. Requests
        pass through Cloudflare, which protects and caches the site and may keep logs under <a href="https://www.cloudflare.com/privacypolicy/">its own policy</a>. Our server keeps
        request logs, and uses your IP address in memory to apply rate limits.
      </p>

      <h2>The apps</h2>
      <p>
        Your chats, projects, and settings stay on your device. Your device's backups may include
        them.
      </p>
      <p>
        To keep the free assistant from being abused, each app proves it is a real copy running on a
        real device (App Attest on Apple devices, a device key on Android). We store a random device
        id and its public key. We also keep daily totals of how much each device and each network (by
        IP address) has used, and delete those totals after 30 days.
      </p>

      <h3>Messages to the assistant</h3>
      <p>
        When you send a message, the app sends the chat to our server, which forwards it to <a href="https://openrouter.ai/privacy">OpenRouter</a>, which runs it on Anthropic's Claude
        model through Amazon Bedrock. Our server does not store your messages. Our OpenRouter account
        only allows providers that don't keep prompts or replies.
      </p>

      <h3>Voice</h3>
      <p>
        The microphone is used only while you dictate or use voice mode. Speech is turned into text on
        your device when it supports that. Otherwise Apple's or Google's speech service turns it into
        text under their own policies. Replies are read aloud on your device.
      </p>

      <h3>Shared links</h3>
      <p>
        When you share a chat or artifact, we store a copy of it, up to the point you shared it, so
        anyone with the link can see it. Share pages ask search engines not to index them. Turning a
        link off deletes our copy.
      </p>

      <h2>Children</h2>
      <p>
        The services are not directed at children under 13, and we don't knowingly collect
        information from them.
      </p>

      <h2>Your choices</h2>
      <p>
        Delete a chat in the app to remove it from your device. Turn off a shared link to delete it
        from our server. To ask about or delete anything else tied to your device, email us.
      </p>

      <h2>Changes</h2>
      <p>
        We may update this policy. The date at the top shows when it last changed.
      </p>
    </.page>
    """
  end
end
