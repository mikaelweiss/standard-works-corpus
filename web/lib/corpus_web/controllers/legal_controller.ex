defmodule CorpusWeb.LegalController do
  @moduledoc false

  use CorpusWeb, :controller

  def terms(conn, _params), do: show(conn, :terms, "Terms of Service")
  def privacy(conn, _params), do: show(conn, :privacy, "Privacy Policy")

  defp show(conn, page, title) do
    conn
    |> CorpusWeb.CacheControl.cache()
    |> put_view(html: CorpusWeb.LegalHTML)
    |> render(page, page_title: title)
  end
end
