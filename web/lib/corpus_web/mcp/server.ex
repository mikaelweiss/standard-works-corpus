defmodule CorpusWeb.Mcp.Server do
  @moduledoc """
  JSON-RPC 2.0 protocol handler for the Standard Works Corpus remote MCP server.

  Supports Streamable HTTP revisions 2025-11-25, 2025-06-18, and 2025-03-26
  with stateless signed `Mcp-Session-Id` tokens.
  """

  alias CorpusWeb.Mcp.{Tools, Urls}

  @protocol_versions ["2025-11-25", "2025-06-18", "2025-03-26"]
  @latest_version "2025-11-25"
  @fallback_version "2025-03-26"
  @batch_versions ["2025-03-26"]
  @max_batch 10

  @session_salt "corpus mcp session"
  @session_max_age 60 * 60 * 24 * 30

  @parse_error -32_700
  @invalid_request -32_600
  @method_not_found -32_601
  @invalid_params -32_602
  @rate_limited -32_029

  def protocol_versions, do: @protocol_versions
  def latest_version, do: @latest_version
  def fallback_version, do: @fallback_version
  def supported_version?(version), do: version in @protocol_versions
  def max_batch, do: @max_batch

  def instructions do
    "Tools for Standard Works Corpus: the full, structured text of the Bible (KJV), " <>
      "Book of Mormon, Doctrine and Covenants, Pearl of Great Price, Westminster Leningrad Codex (Hebrew), " <>
      "and SBL Greek New Testament, with cross-references, speakers, settings, journeys, study notes, and original-language alignments.\n" <>
      "Verification rule: NEVER quote a scripture from memory and NEVER tell the user a quote does not exist without calling `search_verses` first. " <>
      "`search_verses` automatically falls back from exact phrase to keyword and paraphrase matching, so slightly misremembered or modernized quotes still surface the real verse.\n" <>
      "Workflow:\n" <>
      "- Finding a quote or topic: call `search_verses` (use short distinctive phrases or keywords if the first search misses).\n" <>
      "- Reading exact verbatim text: call `read_passage` with a reference like \"John 3:16\" or \"Alma 32:21-26\".\n" <>
      "- Cross-references, speakers, settings, study notes, and Hebrew/Greek under each word: call `get_verse_details`.\n" <>
      "- Original Hebrew or Greek lexicon research: call `search_original_words` (by Strong's number, script, or English gloss).\n" <>
      "- People, places, relationships, and journeys: call `search_entities`, then `get_entity`.\n" <>
      "- Complex multi-table research or counts: call `get_guide`, then run read-only SQL with `query`.\n" <>
      "This server is public and read-only."
  end

  def session_id(version) do
    Phoenix.Token.sign(CorpusWeb.Endpoint, @session_salt, %{"v" => version})
  end

  def verify_session_id(id) when is_binary(id) do
    case Phoenix.Token.verify(CorpusWeb.Endpoint, @session_salt, id, max_age: @session_max_age) do
      {:ok, %{"v" => version}} -> {:ok, version}
      _ -> :error
    end
  end

  def verify_session_id(_), do: :error

  def handle(messages, ctx) when is_list(messages) and messages != [] do
    version = Map.get(ctx, :protocol_version, @fallback_version)

    cond do
      version not in @batch_versions ->
        {:reply,
         error(
           nil,
           @invalid_request,
           "JSON-RPC batches are not supported in protocol #{version}"
         ), %{}}

      length(messages) > @max_batch ->
        {:reply, error(nil, @invalid_request, "A batch may hold at most #{@max_batch} messages"),
         %{}}

      Enum.any?(messages, &match?(%{"method" => "initialize"}, &1)) ->
        {:reply, error(nil, @invalid_request, "initialize must not be part of a batch"), %{}}

      true ->
        handle_batch(messages, ctx)
    end
  end

  def handle(message, ctx) when is_map(message), do: handle_message(message, ctx)
  def handle(_payload, _ctx), do: {:reply, error(nil, @invalid_request, "Invalid Request"), %{}}

  def parse_error, do: error(nil, @parse_error, "Parse error")

  def rate_limited(id, message), do: error(id, @rate_limited, message)

  def error(id, code, message, data \\ nil) do
    err = %{code: code, message: message}
    err = if data, do: Map.put(err, :data, data), else: err
    %{jsonrpc: "2.0", id: id, error: err}
  end

  defp handle_batch(messages, ctx) do
    {responses, meta} =
      Enum.reduce(messages, {[], %{}}, fn message, {responses, meta} ->
        case handle_message(message, ctx) do
          {:reply, response, extra} -> {[response | responses], Map.merge(meta, extra)}
          {:accepted, extra} -> {responses, Map.merge(meta, extra)}
        end
      end)

    case responses do
      [] -> {:accepted, meta}
      _ -> {:reply, Enum.reverse(responses), meta}
    end
  end

  defp handle_message(%{"jsonrpc" => "2.0", "method" => method} = message, ctx)
       when is_binary(method) do
    params = Map.get(message, "params") || %{}

    case Map.fetch(message, "id") do
      {:ok, id} when is_binary(id) or is_integer(id) ->
        request(method, params, id, ctx)

      {:ok, _bad_id} ->
        {:reply, error(nil, @invalid_request, "id must be a string or an integer"), %{}}

      :error ->
        {:accepted, %{}}
    end
  end

  defp handle_message(%{"jsonrpc" => "2.0", "id" => _id} = message, _ctx)
       when is_map_key(message, "result") or is_map_key(message, "error") do
    {:accepted, %{}}
  end

  defp handle_message(message, _ctx) do
    id = if is_map(message), do: valid_id(Map.get(message, "id"))
    {:reply, error(id, @invalid_request, "Invalid Request"), %{}}
  end

  defp valid_id(id) when is_binary(id) or is_integer(id), do: id
  defp valid_id(_), do: nil

  defp request("initialize", params, id, _ctx) when is_map(params) do
    requested = Map.get(params, "protocolVersion")
    version = if supported_version?(requested), do: requested, else: @latest_version

    result = %{
      protocolVersion: version,
      capabilities: %{tools: %{listChanged: false}},
      serverInfo: %{
        name: "standard-works-corpus",
        title: Urls.connector_name(),
        version: server_version(),
        websiteUrl: Urls.site_url(),
        icons: Urls.icons()
      },
      instructions: instructions()
    }

    {:reply, ok(id, result), %{initialized: version}}
  end

  defp request("initialize", _params, id, _ctx) do
    {:reply, error(id, @invalid_params, "params must be an object"), %{}}
  end

  defp request("ping", _params, id, _ctx), do: {:reply, ok(id, %{}), %{}}

  defp request("tools/list", _params, id, _ctx) do
    {:reply, ok(id, %{tools: Tools.list()}), %{}}
  end

  defp request("tools/call", %{"name" => name} = params, id, ctx) when is_binary(name) do
    args = Map.get(params, "arguments") || %{}

    case Tools.find(name) do
      nil ->
        {:reply, error(id, @invalid_params, "Unknown tool: #{name}"), %{}}

      tool ->
        if is_map(args) do
          run_tool(tool, args, id, ctx)
        else
          {:reply, error(id, @invalid_params, "arguments must be an object"), %{}}
        end
    end
  end

  defp request("tools/call", _params, id, _ctx) do
    {:reply, error(id, @invalid_params, "params.name is required"), %{}}
  end

  defp request(method, _params, id, _ctx) do
    {:reply, error(id, @method_not_found, "Method not found: #{method}"), %{}}
  end

  defp run_tool(tool, args, id, %{rate_limit: rate_limit}) when is_function(rate_limit, 1) do
    case rate_limit.(fn -> Tools.call(tool, args) end) do
      {:ok, result} -> {:reply, ok(id, result), %{}}
      {:deny, message} -> {:reply, rate_limited(id, message), %{}}
    end
  end

  defp run_tool(tool, args, id, _ctx) do
    {:reply, ok(id, Tools.call(tool, args)), %{}}
  end

  defp ok(id, result), do: %{jsonrpc: "2.0", id: id, result: result}

  defp server_version do
    case :application.get_key(:corpus, :vsn) do
      {:ok, vsn} -> to_string(vsn)
      _ -> "0.1.0"
    end
  end
end
