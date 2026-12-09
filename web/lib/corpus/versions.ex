defmodule Corpus.Versions do
  @moduledoc """
  The public API versions, one folder each in `priv/versions`.

  A version is a promise about tables and columns. `schema.json` lists every
  table and column the version guarantees. `migrate.sql`, when present,
  reshapes a data release into those tables. `guide.md` is the documentation
  served at `/<version>`.

  Versions are loaded into `:persistent_term` on first access (during boot in
  `Corpus.Database`), so requests never hit the filesystem and keep working
  while an in-place release overwrite replaces `priv/`.
  """

  def all, do: loaded() |> Map.keys() |> Enum.sort()

  def exists?(version), do: Map.has_key?(loaded(), version)

  def latest, do: List.last(all())

  def guide(version), do: Map.fetch!(loaded(), version).guide

  def schema(version), do: Map.fetch!(loaded(), version).schema

  def migration(version), do: Map.fetch!(loaded(), version).migration

  defp loaded do
    root = dir()
    key = {__MODULE__, root}

    case :persistent_term.get(key, nil) do
      nil ->
        data = load_all(root)
        :persistent_term.put(key, data)
        data

      data ->
        data
    end
  end

  defp load_all(root) do
    for version <- root |> File.ls!() |> Enum.sort(), into: %{} do
      version_dir = Path.join(root, version)

      migration =
        case File.read(Path.join(version_dir, "migrate.sql")) do
          {:ok, sql} -> sql
          {:error, :enoent} -> nil
        end

      {version,
       %{
         guide: File.read!(Path.join(version_dir, "guide.md")),
         schema: Path.join(version_dir, "schema.json") |> File.read!() |> Jason.decode!(),
         migration: migration
       }}
    end
  end

  defp dir do
    Application.get_env(:corpus, :versions_dir) || Application.app_dir(:corpus, "priv/versions")
  end
end
