defmodule CorpusWeb.ShareHTML do
  @moduledoc false

  use CorpusWeb, :html

  alias Corpus.AppProxy.Share

  def show(assigns) do
    ~H"""
    <Layouts.app>
      <article class="mx-auto max-w-3xl px-6 py-12">
        <p class="text-sm text-muted-foreground">
          {if @kind == "chat", do: "Shared chat", else: "Shared artifact"} · {Calendar.strftime(
            @updated_at,
            "%B %-d, %Y"
          )}
        </p>
        <h1 class="mt-2 font-serif text-3xl font-semibold tracking-tight">{@share["title"]}</h1>

        <div :if={@kind == "chat"} class="mt-10 space-y-8">
          <%= for item <- @share["items"] do %>
            <.message :if={item["type"] == "message"} role={item["role"]} text={item["text"]} />
            <.artifact :if={item["type"] == "artifact"} artifact={item} />
          <% end %>
        </div>

        <div :if={@kind == "artifact"} class="mt-8">
          <.artifact artifact={@share} full />
        </div>

        <p class="mt-12 border-t pt-6 text-sm text-muted-foreground">
          AI can make mistakes. Please check its work.
          Shared from the Standard Works Corpus app.
        </p>
      </article>
    </Layouts.app>
    <script defer src={~p"/assets/js/share.js"}>
    </script>
    """
  end

  def missing(assigns) do
    ~H"""
    <Layouts.app>
      <section class="mx-auto max-w-3xl px-6 py-24 text-center">
        <h1 class="font-serif text-3xl font-semibold tracking-tight">Link not found</h1>
        <p class="mt-4 text-muted-foreground">
          This link was turned off, or it never existed.
        </p>
      </section>
    </Layouts.app>
    """
  end

  attr :role, :string, required: true
  attr :text, :string, required: true

  defp message(%{role: "user"} = assigns) do
    ~H"""
    <div class="flex justify-end">
      <div class="max-w-[85%] whitespace-pre-wrap rounded-2xl bg-muted px-4 py-3">{@text}</div>
    </div>
    """
  end

  defp message(assigns) do
    ~H"""
    <div data-markdown class={markdown_class()}>{@text}</div>
    """
  end

  attr :artifact, :map, required: true
  attr :full, :boolean, default: false

  defp artifact(assigns) do
    assigns = assign(assigns, :format, Share.format(assigns.artifact["mime_type"]))

    ~H"""
    <figure class="overflow-hidden rounded-xl border">
      <figcaption :if={!@full} class="border-b bg-muted/50 px-4 py-2 text-sm font-medium">
        {@artifact["title"]}
      </figcaption>
      <div :if={@format == :markdown} data-markdown class={["p-5", markdown_class()]} phx-no-format>{@artifact["content"]}</div>
      <iframe
        :if={@format == :html}
        sandbox="allow-scripts"
        srcdoc={@artifact["content"]}
        referrerpolicy="no-referrer"
        loading="lazy"
        title={@artifact["title"]}
        class={["block w-full bg-white", if(@full, do: "h-[80vh]", else: "h-[60vh]")]}
      ></iframe>
      <pre
        :if={@format == :code}
        class="overflow-x-auto p-4 text-sm leading-relaxed"
      ><code>{@artifact["content"]}</code></pre>
    </figure>
    """
  end

  defp markdown_class,
    do: "prose prose-stone max-w-none whitespace-pre-wrap dark:prose-invert"
end
