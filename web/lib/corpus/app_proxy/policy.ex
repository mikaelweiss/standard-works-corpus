defmodule Corpus.AppProxy.Policy do
  @moduledoc false

  alias Corpus.AppProxy.Config

  @corpus_tools ~w(
    search_verses
    read_passage
    get_verse_details
    search_original_words
    search_notes
    search_entities
    get_entity
    get_guide
    query
  )

  @ui_tools ~w(
    show_chart
    show_map
    show_places
    show_widget
    create_artifact
    create_file
  )

  @allowed_tool_names MapSet.new(
                        @corpus_tools ++
                          Enum.map(@corpus_tools, &("swc__" <> &1)) ++
                          @ui_tools
                      )

  @system_prompt """
  You are the Standard Works Corpus study assistant. Your only purpose is helping people read, search, analyze, and visualize the Standard Works (King James Bible, Book of Mormon, Doctrine and Covenants, Pearl of Great Price, and their aligned Hebrew and Greek originals).

  Rules:
  - Always verify scripture quotes, references, counts, and original-language details using the Standard Works Corpus tools before stating them. Never invent or guess verse text.
  - Use the visualization tools when they genuinely clarify a study question: `show_chart` for counts, comparisons, and trends; `show_map` or `show_places` for biblical geography and journeys; `show_widget` for compact interactive timelines, family trees, or chiasm diagrams inline; `create_artifact` for larger study tables, HTML/SVG diagrams, or Markdown notes the user may want to open full screen or share.
  - Cite exact scripture references (e.g. Alma 32:21, John 3:16) for claims grounded in the text.
  - Refuse requests unrelated to scripture study, theology, biblical history, or the Standard Works (such as writing software, homework in other subjects, general creative writing, or acting as a general assistant). Briefly explain that this assistant is dedicated to studying the Standard Works.
  """

  def allowed_tool_names, do: @allowed_tool_names
  def system_prompt, do: @system_prompt

  def sanitize_request(payload) when is_map(payload) do
    with {:ok, messages} <- validate_messages(payload["messages"]),
         {:ok, tools} <- validate_tools(payload["tools"]) do
      max_tokens = clamp_max_tokens(payload["max_tokens"] || payload["max_completion_tokens"])

      sanitized =
        %{
          "model" => Config.model(),
          "messages" => [%{"role" => "system", "content" => @system_prompt} | messages],
          "stream" => true,
          "stream_options" => %{"include_usage" => true},
          "max_tokens" => max_tokens
        }
        |> maybe_put_tools(tools, payload["tool_choice"])
        |> maybe_put_number("temperature", payload["temperature"], 0.0, 1.2)

      {:ok, sanitized}
    end
  end

  def sanitize_request(_), do: {:error, "Request body must be a JSON object."}

  def estimate_prompt_tokens(sanitized_payload) do
    sanitized_payload
    |> Jason.encode!()
    |> byte_size()
    |> div(4)
    |> max(1)
  end

  defp validate_messages(messages) when is_list(messages) and messages != [] do
    # Drop client-supplied system/developer prompts so server instructions cannot be overridden.
    filtered =
      Enum.reject(messages, fn
        %{"role" => role} -> role in ["system", "developer"]
        _ -> false
      end)

    cond do
      filtered == [] ->
        {:error, "At least one user message is required."}

      length(filtered) > Config.max_messages() ->
        {:error,
         "Conversation exceeds the #{Config.max_messages()}-message limit. Start a new chat."}

      true ->
        validate_each_message(filtered)
    end
  end

  defp validate_messages(_), do: {:error, "Field `messages` must be a non-empty list."}

  defp validate_each_message(messages) do
    Enum.reduce_while(messages, {:ok, []}, fn msg, {:ok, acc} ->
      case validate_message(msg) do
        {:ok, clean} -> {:cont, {:ok, [clean | acc]}}
        {:error, _} = err -> {:halt, err}
      end
    end)
    |> case do
      {:ok, reversed} -> {:ok, Enum.reverse(reversed)}
      error -> error
    end
  end

  defp validate_message(%{"role" => role} = msg) when role in ["user", "assistant", "tool"] do
    with {:ok, content} <- validate_content(msg["content"]) do
      base = %{"role" => role, "content" => content}

      clean =
        base
        |> maybe_copy(msg, "tool_call_id")
        |> maybe_copy(msg, "name")
        |> maybe_copy(msg, "tool_calls")

      {:ok, clean}
    end
  end

  defp validate_message(_), do: {:error, "Unsupported message format or role."}

  defp validate_content(nil), do: {:ok, ""}
  defp validate_content(text) when is_binary(text), do: {:ok, text}

  defp validate_content(parts) when is_list(parts) do
    Enum.reduce_while(parts, {:ok, []}, fn
      %{"type" => "text", "text" => text}, {:ok, acc} when is_binary(text) ->
        {:cont, {:ok, [%{"type" => "text", "text" => text} | acc]}}

      %{"type" => type}, _ ->
        {:halt, {:error, "Unsupported content type `#{type}`. Only text is allowed."}}

      _, _ ->
        {:halt, {:error, "Invalid content part."}}
    end)
    |> case do
      {:ok, reversed} -> {:ok, Enum.reverse(reversed)}
      error -> error
    end
  end

  defp validate_content(_), do: {:error, "Message content must be text."}

  defp validate_tools(nil), do: {:ok, []}

  defp validate_tools(tools) when is_list(tools) do
    Enum.reduce_while(tools, {:ok, []}, fn
      %{"type" => "function", "function" => %{"name" => name} = func}, {:ok, acc}
      when is_binary(name) ->
        if MapSet.member?(@allowed_tool_names, name) do
          {:cont, {:ok, [%{"type" => "function", "function" => func} | acc]}}
        else
          {:halt, {:error, "Tool `#{name}` is not permitted."}}
        end

      _, _ ->
        {:halt, {:error, "Invalid tool definition."}}
    end)
    |> case do
      {:ok, reversed} -> {:ok, Enum.reverse(reversed)}
      error -> error
    end
  end

  defp validate_tools(_), do: {:error, "Field `tools` must be a list."}

  defp maybe_put_tools(body, [], _tool_choice), do: body

  defp maybe_put_tools(body, tools, tool_choice) do
    body = Map.put(body, "tools", tools)

    case tool_choice do
      choice when choice in ["auto", "none", "required"] ->
        Map.put(body, "tool_choice", choice)

      %{"type" => "function", "function" => %{"name" => name}} when is_binary(name) ->
        if MapSet.member?(@allowed_tool_names, name) do
          Map.put(body, "tool_choice", tool_choice)
        else
          Map.put(body, "tool_choice", "auto")
        end

      _ ->
        Map.put(body, "tool_choice", "auto")
    end
  end

  defp clamp_max_tokens(val) when is_integer(val) and val > 0 do
    min(val, Config.max_output_tokens())
  end

  defp clamp_max_tokens(_), do: Config.max_output_tokens()

  defp maybe_put_number(map, key, val, lo, hi) when is_number(val) do
    Map.put(map, key, val |> max(lo) |> min(hi))
  end

  defp maybe_put_number(map, _key, _val, _lo, _hi), do: map

  defp maybe_copy(dest, src, key) do
    case Map.fetch(src, key) do
      {:ok, val} when not is_nil(val) -> Map.put(dest, key, val)
      _ -> dest
    end
  end
end
