defmodule Corpus.AppProxy.Store do
  @moduledoc false

  use GenServer

  alias Corpus.AppProxy.Config
  alias Exqlite.Sqlite3

  @challenge_ttl_seconds 300
  @usage_retention_days 30

  def start_link(opts \\ []) do
    name = Keyword.get(opts, :name, __MODULE__)
    GenServer.start_link(__MODULE__, opts, name: name)
  end

  def issue_challenge(server \\ __MODULE__) do
    GenServer.call(server, :issue_challenge)
  end

  def consume_challenge(nonce, server \\ __MODULE__) when is_binary(nonce) do
    GenServer.call(server, {:consume_challenge, nonce})
  end

  def register_key(key_id, public_key, environment, server \\ __MODULE__) do
    GenServer.call(server, {:register_key, key_id, public_key, environment})
  end

  def get_key(key_id, server \\ __MODULE__) do
    GenServer.call(server, {:get_key, key_id})
  end

  def advance_sign_count(key_id, new_count, server \\ __MODULE__) do
    GenServer.call(server, {:advance_sign_count, key_id, new_count})
  end

  def check_budget(device_id, ip, server \\ __MODULE__) do
    GenServer.call(server, {:check_budget, device_id, ip})
  end

  @doc """
  Adds one request's tokens and cost to today's device, network, and global totals.
  `usage` has `input_tokens`, `cached_input_tokens`, `output_tokens`, and `cost_nanodollars`.
  """
  def record_usage(device_id, ip, usage, server \\ __MODULE__) do
    GenServer.call(server, {:record_usage, device_id, ip, usage})
  end

  def get_usage(device_id, server \\ __MODULE__) do
    GenServer.call(server, {:get_usage, device_id})
  end

  @doc """
  Saves what a device shares under one link, keeping the link's id when it shares the same
  chat or artifact again. Returns `{:ok, id}` or `{:error, :too_many_shares}`.
  """
  def put_share(device_id, kind, subject, title, body, server \\ __MODULE__) do
    GenServer.call(server, {:put_share, device_id, kind, subject, title, body})
  end

  @doc "The link id a device has for a chat or artifact, or `nil` when it isn't shared."
  def share_id(device_id, kind, subject, server \\ __MODULE__) do
    GenServer.call(server, {:share_id, device_id, kind, subject})
  end

  def delete_share(device_id, kind, subject, server \\ __MODULE__) do
    GenServer.call(server, {:delete_share, device_id, kind, subject})
  end

  @doc "The shared content behind a link id: `%{kind, title, body, updated_at}` or `nil`."
  def get_share(id, server \\ __MODULE__) when is_binary(id) do
    GenServer.call(server, {:get_share, id})
  end

  @impl true
  def init(opts) do
    path = Keyword.get_lazy(opts, :db_path, &Config.db_path/0)
    File.mkdir_p!(Path.dirname(path))
    {:ok, conn} = Sqlite3.open(path)
    migrate!(conn)
    {:ok, %{conn: conn, path: path}}
  end

  @impl true
  def terminate(_reason, %{conn: conn}) do
    Sqlite3.close(conn)
    :ok
  end

  @impl true
  def handle_call(:issue_challenge, _from, %{conn: conn} = state) do
    now = System.system_time(:second)
    exec!(conn, "DELETE FROM challenges WHERE expires_at < ?1", [now])
    nonce = :crypto.strong_rand_bytes(32) |> Base.url_encode64(padding: false)
    expires_at = now + @challenge_ttl_seconds
    exec!(conn, "INSERT INTO challenges (nonce, expires_at) VALUES (?1, ?2)", [nonce, expires_at])
    {:reply, {:ok, nonce, expires_at}, state}
  end

  def handle_call({:consume_challenge, nonce}, _from, %{conn: conn} = state) do
    now = System.system_time(:second)

    reply =
      case query_one!(conn, "SELECT expires_at FROM challenges WHERE nonce = ?1", [nonce]) do
        [expires_at] when expires_at >= now ->
          exec!(conn, "DELETE FROM challenges WHERE nonce = ?1", [nonce])
          :ok

        [_expired] ->
          exec!(conn, "DELETE FROM challenges WHERE nonce = ?1", [nonce])
          {:error, :expired_challenge}

        nil ->
          {:error, :invalid_challenge}
      end

    {:reply, reply, state}
  end

  def handle_call({:register_key, key_id, public_key, environment}, _from, %{conn: conn} = state) do
    now = System.system_time(:second)

    reply =
      case query_one!(conn, "SELECT key_id FROM attested_keys WHERE key_id = ?1", [key_id]) do
        [_] ->
          {:error, :already_registered}

        nil ->
          exec!(
            conn,
            """
            INSERT INTO attested_keys (key_id, public_key, sign_count, environment, created_at, last_used_at)
            VALUES (?1, ?2, 0, ?3, ?4, ?4)
            """,
            [key_id, public_key, to_string(environment), now]
          )

          :ok
      end

    {:reply, reply, state}
  end

  def handle_call({:get_key, key_id}, _from, %{conn: conn} = state) do
    reply =
      case query_one!(
             conn,
             "SELECT public_key, sign_count, environment FROM attested_keys WHERE key_id = ?1",
             [key_id]
           ) do
        [public_key, sign_count, environment] ->
          {:ok,
           %{
             key_id: key_id,
             public_key: public_key,
             sign_count: sign_count,
             environment: environment
           }}

        nil ->
          :error
      end

    {:reply, reply, state}
  end

  def handle_call({:advance_sign_count, key_id, new_count}, _from, %{conn: conn} = state) do
    now = System.system_time(:second)

    reply =
      case query_one!(conn, "SELECT sign_count FROM attested_keys WHERE key_id = ?1", [key_id]) do
        [old_count] when new_count > old_count ->
          exec!(
            conn,
            "UPDATE attested_keys SET sign_count = ?1, last_used_at = ?2 WHERE key_id = ?3",
            [new_count, now, key_id]
          )

          :ok

        [_old_count] ->
          {:error, :replay_detected}

        nil ->
          {:error, :unknown_key}
      end

    {:reply, reply, state}
  end

  def handle_call({:check_budget, device_id, ip}, _from, %{conn: conn} = state) do
    day = today_iso()
    device_usage = fetch_usage(conn, day, "device", device_id)
    ip_usage = fetch_usage(conn, day, "ip", ip)
    global_usage = fetch_usage(conn, day, "global", "all")

    device_limit = Config.daily_budget_nanodollars()
    ip_limit = Config.ip_daily_budget_nanodollars()
    global_limit = Config.global_daily_budget_nanodollars()

    summary = format_usage(device_usage, device_limit)

    reply =
      cond do
        global_usage.cost_nanodollars >= global_limit ->
          {:deny, :global_budget_exceeded, summary}

        device_usage.cost_nanodollars >= device_limit ->
          {:deny, :device_budget_exceeded, summary}

        ip_usage.cost_nanodollars >= ip_limit ->
          {:deny, :ip_budget_exceeded, summary}

        true ->
          {:ok, summary}
      end

    {:reply, reply, state}
  end

  def handle_call({:record_usage, device_id, ip, usage}, _from, %{conn: conn} = state) do
    day = today_iso()
    oldest_kept = Date.utc_today() |> Date.add(-@usage_retention_days) |> Date.to_iso8601()
    exec!(conn, "DELETE FROM daily_usage WHERE day < ?1", [oldest_kept])

    %{
      input_tokens: input_tokens,
      cached_input_tokens: cached_input_tokens,
      output_tokens: output_tokens,
      cost_nanodollars: cost
    } = usage

    upsert_usage!(
      conn,
      day,
      "device",
      device_id,
      input_tokens,
      cached_input_tokens,
      output_tokens,
      cost
    )

    upsert_usage!(conn, day, "ip", ip, input_tokens, cached_input_tokens, output_tokens, cost)

    upsert_usage!(
      conn,
      day,
      "global",
      "all",
      input_tokens,
      cached_input_tokens,
      output_tokens,
      cost
    )

    device_usage = fetch_usage(conn, day, "device", device_id)
    {:reply, {:ok, format_usage(device_usage, Config.daily_budget_nanodollars())}, state}
  end

  def handle_call(
        {:put_share, device_id, kind, subject, title, body},
        _from,
        %{conn: conn} = state
      ) do
    now = System.system_time(:second)

    reply =
      case query_one!(
             conn,
             "SELECT id FROM shares WHERE device_id = ?1 AND kind = ?2 AND subject = ?3",
             [
               device_id,
               kind,
               subject
             ]
           ) do
        [id] ->
          exec!(conn, "UPDATE shares SET title = ?2, body = ?3, updated_at = ?4 WHERE id = ?1", [
            id,
            title,
            body,
            now
          ])

          {:ok, id}

        nil ->
          [count] =
            query_one!(conn, "SELECT COUNT(*) FROM shares WHERE device_id = ?1", [device_id])

          if count >= Config.max_shares_per_device() do
            {:error, :too_many_shares}
          else
            id = :crypto.strong_rand_bytes(12) |> Base.url_encode64(padding: false)

            exec!(
              conn,
              """
              INSERT INTO shares (id, device_id, kind, subject, title, body, created_at, updated_at)
              VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, ?7)
              """,
              [id, device_id, kind, subject, title, body, now]
            )

            {:ok, id}
          end
      end

    {:reply, reply, state}
  end

  def handle_call({:share_id, device_id, kind, subject}, _from, %{conn: conn} = state) do
    row =
      query_one!(
        conn,
        "SELECT id FROM shares WHERE device_id = ?1 AND kind = ?2 AND subject = ?3",
        [
          device_id,
          kind,
          subject
        ]
      )

    {:reply, row && hd(row), state}
  end

  def handle_call({:delete_share, device_id, kind, subject}, _from, %{conn: conn} = state) do
    exec!(conn, "DELETE FROM shares WHERE device_id = ?1 AND kind = ?2 AND subject = ?3", [
      device_id,
      kind,
      subject
    ])

    {:reply, :ok, state}
  end

  def handle_call({:get_share, id}, _from, %{conn: conn} = state) do
    reply =
      case query_one!(conn, "SELECT kind, title, body, updated_at FROM shares WHERE id = ?1", [id]) do
        [kind, title, body, updated_at] ->
          %{kind: kind, title: title, body: body, updated_at: updated_at}

        nil ->
          nil
      end

    {:reply, reply, state}
  end

  def handle_call({:get_usage, device_id}, _from, %{conn: conn} = state) do
    day = today_iso()
    device_usage = fetch_usage(conn, day, "device", device_id)
    {:reply, format_usage(device_usage, Config.daily_budget_nanodollars()), state}
  end

  defp migrate!(conn) do
    :ok = Sqlite3.execute(conn, "PRAGMA journal_mode = WAL;")
    :ok = Sqlite3.execute(conn, "PRAGMA synchronous = NORMAL;")
    :ok = Sqlite3.execute(conn, "PRAGMA busy_timeout = 5000;")

    :ok =
      Sqlite3.execute(conn, """
      CREATE TABLE IF NOT EXISTS attested_keys (
        key_id TEXT PRIMARY KEY,
        public_key BLOB NOT NULL,
        sign_count INTEGER NOT NULL DEFAULT 0,
        environment TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        last_used_at INTEGER NOT NULL
      );
      """)

    :ok =
      Sqlite3.execute(conn, """
      CREATE TABLE IF NOT EXISTS challenges (
        nonce TEXT PRIMARY KEY,
        expires_at INTEGER NOT NULL
      );
      """)

    :ok =
      Sqlite3.execute(conn, """
      CREATE TABLE IF NOT EXISTS shares (
        id TEXT PRIMARY KEY,
        device_id TEXT NOT NULL,
        kind TEXT NOT NULL,
        subject TEXT NOT NULL,
        title TEXT NOT NULL,
        body TEXT NOT NULL,
        created_at INTEGER NOT NULL,
        updated_at INTEGER NOT NULL,
        UNIQUE (device_id, kind, subject)
      );
      """)

    :ok =
      Sqlite3.execute(conn, """
      CREATE TABLE IF NOT EXISTS daily_usage (
        day TEXT NOT NULL,
        scope TEXT NOT NULL,
        subject TEXT NOT NULL,
        input_tokens INTEGER NOT NULL DEFAULT 0,
        cached_input_tokens INTEGER NOT NULL DEFAULT 0,
        output_tokens INTEGER NOT NULL DEFAULT 0,
        cost_nanodollars INTEGER NOT NULL DEFAULT 0,
        request_count INTEGER NOT NULL DEFAULT 0,
        PRIMARY KEY (day, scope, subject)
      );
      """)
  end

  defp upsert_usage!(
         conn,
         day,
         scope,
         subject,
         input_tokens,
         cached_input_tokens,
         output_tokens,
         cost
       ) do
    exec!(
      conn,
      """
      INSERT INTO daily_usage (day, scope, subject, input_tokens, cached_input_tokens, output_tokens, cost_nanodollars, request_count)
      VALUES (?1, ?2, ?3, ?4, ?5, ?6, ?7, 1)
      ON CONFLICT(day, scope, subject) DO UPDATE SET
        input_tokens = input_tokens + excluded.input_tokens,
        cached_input_tokens = cached_input_tokens + excluded.cached_input_tokens,
        output_tokens = output_tokens + excluded.output_tokens,
        cost_nanodollars = cost_nanodollars + excluded.cost_nanodollars,
        request_count = request_count + 1
      """,
      [day, scope, subject, input_tokens, cached_input_tokens, output_tokens, cost]
    )
  end

  defp fetch_usage(conn, day, scope, subject) do
    case query_one!(
           conn,
           """
           SELECT input_tokens, cached_input_tokens, output_tokens, cost_nanodollars, request_count
           FROM daily_usage
           WHERE day = ?1 AND scope = ?2 AND subject = ?3
           """,
           [day, scope, subject]
         ) do
      [input, cached, output, cost, count] ->
        %{
          input_tokens: input,
          cached_input_tokens: cached,
          output_tokens: output,
          cost_nanodollars: cost,
          request_count: count
        }

      nil ->
        %{
          input_tokens: 0,
          cached_input_tokens: 0,
          output_tokens: 0,
          cost_nanodollars: 0,
          request_count: 0
        }
    end
  end

  defp format_usage(usage, limit_nanodollars) do
    used = usage.cost_nanodollars
    remaining = max(limit_nanodollars - used, 0)
    used_usd = Float.round(used / 1_000_000_000, 6)
    limit_usd = Float.round(limit_nanodollars / 1_000_000_000, 6)
    remaining_usd = Float.round(remaining / 1_000_000_000, 6)

    percent_used =
      if limit_nanodollars > 0 do
        min(Float.round(used * 100.0 / limit_nanodollars, 2), 100.0)
      else
        100.0
      end

    %{
      used_usd: used_usd,
      limit_usd: limit_usd,
      remaining_usd: remaining_usd,
      used_nanodollars: used,
      limit_nanodollars: limit_nanodollars,
      remaining_nanodollars: remaining,
      percent_used: percent_used,
      request_count: usage.request_count,
      input_tokens: usage.input_tokens,
      cached_input_tokens: usage.cached_input_tokens,
      output_tokens: usage.output_tokens,
      resets_at: next_utc_midnight_iso()
    }
  end

  defp today_iso, do: Date.utc_today() |> Date.to_iso8601()

  defp next_utc_midnight_iso do
    Date.utc_today()
    |> Date.add(1)
    |> DateTime.new!(~T[00:00:00], "Etc/UTC")
    |> DateTime.to_iso8601()
  end

  defp exec!(conn, sql, params) do
    {:ok, stmt} = Sqlite3.prepare(conn, sql)

    try do
      :ok = Sqlite3.bind(stmt, params)
      :done = Sqlite3.step(conn, stmt)
    after
      Sqlite3.release(conn, stmt)
    end
  end

  defp query_one!(conn, sql, params) do
    {:ok, stmt} = Sqlite3.prepare(conn, sql)

    try do
      :ok = Sqlite3.bind(stmt, params)

      case Sqlite3.step(conn, stmt) do
        {:row, row} -> row
        :done -> nil
      end
    after
      Sqlite3.release(conn, stmt)
    end
  end
end
