defmodule CorpusWeb.LegalControllerTest do
  use CorpusWeb.ConnCase, async: true

  test "serves the terms and privacy policy, linked from the footer", %{conn: conn} do
    terms = conn |> get("/terms") |> html_response(200)
    assert terms =~ "Terms of Service"
    assert terms =~ "Weiss Solutions LLC"
    assert terms =~ ~s(href="/privacy")

    privacy = build_conn() |> get("/privacy") |> html_response(200)
    assert privacy =~ "Privacy Policy"
    assert privacy =~ "support@weisssolutions.org"
  end
end
