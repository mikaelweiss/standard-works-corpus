defmodule CorpusWeb.ShareController do
  @moduledoc false

  use CorpusWeb, :controller

  alias Corpus.AppProxy.{Config, RateLimit, Share, Store}
  alias CorpusWeb.{AppController, CacheControl}

  def chat_access(conn, %{"id" => subject}) do
    with_device(conn, subject, fn device_id ->
      case Store.share_id(device_id, "chat", subject) do
        nil -> json(conn, %{access: "only_me"})
        id -> json(conn, %{access: "anyone_with_link", url: url(id)})
      end
    end)
  end

  def put_chat(conn, %{"id" => subject}), do: put(conn, "chat", subject, &Share.chat/1)

  def delete_chat(conn, %{"id" => subject}) do
    with_device(conn, subject, fn device_id ->
      :ok = Store.delete_share(device_id, "chat", subject)
      json(conn, %{access: "only_me"})
    end)
  end

  def put_artifact(conn, %{"id" => subject}),
    do: put(conn, "artifact", subject, &Share.artifact/1)

  def show(conn, %{"id" => id}) do
    conn =
      conn
      |> CacheControl.no_store()
      |> put_resp_header("x-robots-tag", "noindex, nofollow")

    with true <- Share.valid_subject?(id),
         %{} = share <- Store.get_share(id),
         {:ok, body} <- Jason.decode(share.body) do
      conn
      |> put_view(html: CorpusWeb.ShareHTML)
      |> render(:show,
        page_title: body["title"],
        noindex: true,
        kind: share.kind,
        share: body,
        updated_at: DateTime.from_unix!(share.updated_at)
      )
    else
      _ ->
        conn
        |> put_status(:not_found)
        |> put_view(html: CorpusWeb.ShareHTML)
        |> render(:missing, page_title: "Link not found", noindex: true)
    end
  end

  defp put(conn, kind, subject, check) do
    with_device(conn, subject, fn device_id ->
      with :ok <- RateLimit.share(device_id),
           {:ok, body, conn} <- read_body_capped(conn),
           {:ok, params} <- decode(body),
           {:ok, share} <- check.(params),
           {:ok, id} <-
             Store.put_share(device_id, kind, subject, share["title"], Jason.encode!(share)) do
        json(conn, %{access: "anyone_with_link", url: url(id)})
      else
        {:deny, message} ->
          error(conn, 429, message)

        {:error, :too_many_shares} ->
          error(conn, 429, "You've shared too many chats. Turn off an old link first.")

        {:error, :too_large} ->
          error(conn, 413, "This is too large to share.")

        {:error, message} ->
          error(conn, 400, message)
      end
    end)
  end

  defp with_device(conn, subject, fun) do
    conn = CacheControl.no_store(conn)

    with {:ok, device_id} <- AppController.authenticate_bearer(conn),
         true <- Share.valid_subject?(subject) || {:error, "That isn't a valid id."} do
      fun.(device_id)
    else
      {:error, "Valid app session token is required." = message} -> error(conn, 401, message)
      {:error, message} -> error(conn, 400, message)
    end
  end

  defp read_body_capped(conn) do
    case Plug.Conn.read_body(conn, length: Config.max_body_bytes()) do
      {:ok, body, conn} -> {:ok, body, conn}
      {:more, _chunk, _conn} -> {:error, :too_large}
      {:error, _} -> {:error, "Could not read the request."}
    end
  end

  defp decode(body) do
    case Jason.decode(body) do
      {:ok, %{} = map} -> {:ok, map}
      _ -> {:error, "Request body must be a JSON object."}
    end
  end

  defp url(id), do: CorpusWeb.Endpoint.url() <> "/share/" <> id

  defp error(conn, status, message) do
    conn
    |> put_status(status)
    |> json(%{error: %{message: message}})
  end
end
