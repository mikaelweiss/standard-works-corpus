defmodule Corpus.VersionsTest do
  use ExUnit.Case, async: false

  alias Corpus.Versions

  @moduletag :tmp_dir

  test "caches versions in memory so requests survive priv/versions removal", %{tmp_dir: tmp_dir} do
    previous = Application.get_env(:corpus, :versions_dir)
    versions_dir = Path.join(tmp_dir, "versions")
    v1_dir = Path.join(versions_dir, "v1")
    File.mkdir_p!(v1_dir)
    File.write!(Path.join(v1_dir, "guide.md"), "# Guide v1\n")
    File.write!(Path.join(v1_dir, "schema.json"), ~s({"word":["id","text"]}))

    Application.put_env(:corpus, :versions_dir, versions_dir)

    on_exit(fn ->
      Application.put_env(:corpus, :versions_dir, previous)
      :persistent_term.erase({Versions, versions_dir})
    end)

    assert Versions.all() == ["v1"]
    assert Versions.latest() == "v1"
    assert Versions.exists?("v1")
    assert Versions.guide("v1") == "# Guide v1\n"
    assert Versions.schema("v1") == %{"word" => ["id", "text"]}
    assert Versions.migration("v1") == nil

    # Simulate an in-place release overwrite removing priv/versions
    File.rm_rf!(versions_dir)

    assert Versions.all() == ["v1"]
    assert Versions.exists?("v1")
    assert Versions.guide("v1") == "# Guide v1\n"
    assert Versions.schema("v1") == %{"word" => ["id", "text"]}
  end
end
