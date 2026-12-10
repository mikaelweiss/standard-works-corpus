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

  @efforts ~w(none minimal low medium high xhigh max)
  @summaries ~w(auto concise detailed)

  def sanitize_request(payload) when is_map(payload) do
    with {:ok, input} <- validate_input(payload["input"]),
         {:ok, tools} <- validate_tools(payload["tools"]) do
      sanitized =
        %{
          "model" => Config.model(),
          "instructions" => @system_prompt,
          "input" => input,
          "stream" => true,
          "store" => false,
          "max_output_tokens" => clamp_max_tokens(payload["max_output_tokens"]),
          "reasoning" => reasoning(payload["reasoning"]),
          "provider" => %{"only" => [Config.provider()], "allow_fallbacks" => false}
        }
        |> maybe_put_tools(tools, payload["tool_choice"])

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

  defp validate_input(text) when is_binary(text) and text != "" do
    {:ok, [%{"type" => "message", "role" => "user", "content" => [input_text(text)]}]}
  end

  defp validate_input(items) when is_list(items) do
    # Drop client-supplied system and developer messages so server instructions cannot be overridden.
    items =
      Enum.reject(items, fn
        %{"role" => role} -> role in ["system", "developer"]
        _ -> false
      end)

    cond do
      not Enum.any?(items, &match?(%{"role" => "user"}, &1)) ->
        {:error, "At least one user message is required."}

      length(items) > Config.max_input_items() ->
        {:error, "This chat is too long. Start a new chat."}

      true ->
        map_all(items, &validate_item/1)
    end
  end

  defp validate_input(_), do: {:error, "Field `input` must be a non-empty list."}

  defp validate_item(%{"role" => role} = item) when role in ["user", "assistant"] do
    with {:ok, content} <- validate_content(role, item["content"]) do
      {:ok, %{"type" => "message", "role" => role, "content" => content}}
    end
  end

  defp validate_item(%{"type" => "function_call", "call_id" => id, "name" => name} = item)
       when is_binary(id) and is_binary(name) do
    if MapSet.member?(@allowed_tool_names, name) do
      arguments = if is_binary(item["arguments"]), do: item["arguments"], else: "{}"

      {:ok,
       %{"type" => "function_call", "call_id" => id, "name" => name, "arguments" => arguments}}
    else
      {:error, "Tool `#{name}` is not permitted."}
    end
  end

  defp validate_item(%{"type" => "function_call_output", "call_id" => id, "output" => output})
       when is_binary(id) and is_binary(output) do
    {:ok, %{"type" => "function_call_output", "call_id" => id, "output" => output}}
  end

  # Reasoning items carry the provider's signature, which only verifies when they go back unchanged.
  defp validate_item(%{"type" => "reasoning"} = item), do: {:ok, item}

  defp validate_item(%{"type" => type}) when is_binary(type),
    do: {:error, "Unsupported input item `#{type}`."}

  defp validate_item(_), do: {:error, "Unsupported input item."}

  defp validate_content(role, text) when is_binary(text), do: {:ok, [text_part(role, text)]}

  defp validate_content(role, parts) when is_list(parts) and parts != [] do
    map_all(parts, fn
      %{"type" => type, "text" => text}
      when type in ["input_text", "output_text"] and is_binary(text) ->
        {:ok, text_part(role, text)}

      %{"type" => type} ->
        {:error, "Unsupported content type `#{type}`. Only text is allowed."}

      _ ->
        {:error, "Invalid content part."}
    end)
  end

  defp validate_content(_role, _), do: {:error, "Message content must be text."}

  defp text_part("assistant", text), do: %{"type" => "output_text", "text" => text}
  defp text_part(_role, text), do: input_text(text)

  defp input_text(text), do: %{"type" => "input_text", "text" => text}

  defp validate_tools(nil), do: {:ok, []}

  defp validate_tools(tools) when is_list(tools) do
    map_all(tools, fn
      %{"type" => "function", "name" => name} = tool when is_binary(name) ->
        if MapSet.member?(@allowed_tool_names, name) do
          {:ok, Map.take(tool, ["type", "name", "description", "parameters", "strict"])}
        else
          {:error, "Tool `#{name}` is not permitted."}
        end

      _ ->
        {:error, "Invalid tool definition."}
    end)
  end

  defp validate_tools(_), do: {:error, "Field `tools` must be a list."}

  defp maybe_put_tools(body, [], _tool_choice), do: body

  defp maybe_put_tools(body, tools, tool_choice) do
    choice =
      case tool_choice do
        choice when choice in ["auto", "none", "required"] ->
          choice

        %{"type" => "function", "name" => name} when is_binary(name) ->
          if MapSet.member?(@allowed_tool_names, name),
            do: %{"type" => "function", "name" => name},
            else: "auto"

        _ ->
          "auto"
      end

    Map.merge(body, %{"tools" => tools, "tool_choice" => choice})
  end

  defp reasoning(%{"effort" => effort} = reasoning) when effort in @efforts do
    case reasoning["summary"] do
      summary when summary in @summaries -> %{"effort" => effort, "summary" => summary}
      _ -> %{"effort" => effort}
    end
  end

  defp reasoning(_), do: %{"effort" => "medium"}

  defp clamp_max_tokens(val) when is_integer(val) and val > 0 do
    min(val, Config.max_output_tokens())
  end

  defp clamp_max_tokens(_), do: Config.max_output_tokens()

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
