defmodule Corpus.AppProxy.Share do
  @moduledoc """
  Checks what the app shares. A shared chat is its title and its messages and artifacts in order.
  A shared artifact is its title, type, and text. Everything is text, so the share page can
  show it without fetching anything.
  """

  @max_title 200
  @max_items 500
  @subject ~r/\A[A-Za-z0-9._:-]{1,128}\z/

  def valid_subject?(subject), do: is_binary(subject) and Regex.match?(@subject, subject)

  def chat(%{"items" => items} = params) when is_list(items) and items != [] do
    cond do
      length(items) > @max_items ->
        {:error, "This chat is too long to share."}

      true ->
        with {:ok, items} <- map_all(items, &item/1) do
          {:ok, %{"title" => title(params["title"], "Shared chat"), "items" => items}}
        end
    end
  end

  def chat(_), do: {:error, "A shared chat needs at least one message."}

  def artifact(params) when is_map(params) do
    with {:ok, artifact} <- artifact_item(params) do
      {:ok, Map.delete(artifact, "type")}
    end
  end

  def artifact(_), do: {:error, "Request body must be a JSON object."}

  @doc "How the share page shows an artifact's text."
  def format(mime_type) do
    case mime_type do
      "text/markdown" -> :markdown
      "text/html" -> :html
      "image/svg+xml" -> :html
      _ -> :code
    end
  end

  defp item(%{"type" => "message", "role" => role, "text" => text})
       when role in ["user", "assistant"] and is_binary(text) do
    {:ok, %{"type" => "message", "role" => role, "text" => text}}
  end

  defp item(%{"type" => "artifact"} = params), do: artifact_item(params)
  defp item(_), do: {:error, "Only messages and artifacts can be shared."}

  defp artifact_item(%{"content" => content} = params) when is_binary(content) do
    case mime_type(params["mime_type"]) do
      nil ->
        {:error, "This kind of artifact can't be shared."}

      mime ->
        {:ok,
         %{
           "type" => "artifact",
           "title" => title(params["title"], "Artifact"),
           "mime_type" => mime,
           "content" => content
         }}
    end
  end

  defp artifact_item(_), do: {:error, "An artifact needs its text."}

  defp mime_type(mime) when is_binary(mime) do
    mime = mime |> String.split(";") |> hd() |> String.trim() |> String.downcase()

    cond do
      mime in ["text/markdown", "text/x-markdown"] ->
        "text/markdown"

      mime in ["text/html", "image/svg+xml"] ->
        mime

      String.starts_with?(mime, "text/") ->
        mime

      mime in ["application/json", "application/javascript", "application/xml", "application/sql"] ->
        mime

      true ->
        nil
    end
  end

  defp mime_type(_), do: nil

  defp title(title, fallback) when is_binary(title) do
    case String.trim(title) do
      "" -> fallback
      trimmed -> String.slice(trimmed, 0, @max_title)
    end
  end

  defp title(_, fallback), do: fallback

  defp map_all(list, fun) do
    Enum.reduce_while(list, {:ok, []}, fn element, {:ok, acc} ->
      case fun.(element) do
        {:ok, clean} -> {:cont, {:ok, [clean | acc]}}
        {:error, _} = error -> {:halt, error}
      end
    end)
    |> case do
      {:ok, reversed} -> {:ok, Enum.reverse(reversed)}
      error -> error
    end
  end
end
