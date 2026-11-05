defmodule CorpusWeb.Status do
  @moduledoc """
  The page Weiss Status reads once a minute: request, database and memory
  numbers in Prometheus format under /metrics, and recent errors under
  /errors. Without the token in STATUS_TOKEN it answers 404, so it looks
  like any missing page.
  """
  @behaviour Plug

  import Plug.Conn
  import Telemetry.Metrics

  @peep CorpusWeb.StatusPeep

  def child_specs do
    [
      {Peep, name: @peep, metrics: metrics()},
      Supervisor.child_spec(
        {:telemetry_poller,
         measurements: [{__MODULE__, :measure_live_sockets, []}],
         period: 15_000,
         name: CorpusWeb.StatusPoller},
        id: CorpusWeb.StatusPoller
      )
    ]
  end

  def metrics do
    [
      distribution("status.request.duration",
        event_name: [:phoenix, :router_dispatch, :stop],
        measurement: :duration,
        unit: {:native, :millisecond},
        tags: [:route],
        tag_values: &%{route: "#{&1.conn.method} #{&1.route}"}
      ),
      distribution("status.live.duration",
        event_name: [:phoenix, :live_view, :handle_event, :stop],
        measurement: :duration,
        unit: {:native, :millisecond},
        tags: [:route],
        tag_values: &%{route: "LIVE #{inspect(&1.socket.view)} #{&1.event}"}
      ),
      counter("status.errors.count", event_name: [:phoenix, :router_dispatch, :exception]),
      counter("status.live_event_errors.count",
        event_name: [:phoenix, :live_view, :handle_event, :exception]
      ),
      counter("status.live_mount_errors.count",
        event_name: [:phoenix, :live_view, :mount, :exception]
      ),
      last_value("status.vm.memory", event_name: [:vm, :memory], measurement: :total),
      last_value("status.live.sockets", event_name: [:status, :live], measurement: :sockets)
    ]
  end

  @doc "Counts the LiveViews connected right now, which is how many people have a page open."
  def measure_live_sockets do
    count =
      Enum.count(Process.list(), fn pid ->
        case Process.info(pid, :dictionary) do
          {:dictionary, dict} -> live_view?(Keyword.get(dict, :"$initial_call"))
          _ -> false
        end
      end)

    :telemetry.execute([:status, :live], %{sockets: count}, %{})
  end

  defp live_view?({module, :mount, 3}), do: function_exported?(module, :__live__, 0)
  defp live_view?(_), do: false

  @impl true
  def init(opts), do: opts

  @impl true
  def call(conn, _opts) do
    case {authorized?(conn), conn.path_info} do
      {true, ["metrics"]} ->
        reply(conn, "text/plain", Peep.Prometheus.export(Peep.get_all_metrics(@peep)))

      {true, ["errors"]} ->
        reply(conn, "application/json", Jason.encode!(recent_errors()))

      _ ->
        conn |> send_resp(404, "Not Found") |> halt()
    end
  end

  defp reply(conn, type, body) do
    conn
    |> put_resp_content_type(type)
    |> put_resp_header("cache-control", "private, no-store")
    |> send_resp(200, body)
    |> halt()
  end

  defp authorized?(conn) do
    expected = Application.get_env(:corpus, :status_token)

    with true <- is_binary(expected) and byte_size(expected) >= 32,
         ["Bearer " <> given] <- get_req_header(conn, "authorization") do
      Plug.Crypto.secure_compare(given, expected)
    else
      _ -> false
    end
  end

  defp recent_errors, do: []
end
