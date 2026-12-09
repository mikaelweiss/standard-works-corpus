defmodule Corpus.AppProxy.Attest do
  @moduledoc false

  require Record

  alias Corpus.AppProxy.Config

  Record.defrecordp(
    :otp_certificate,
    :OTPCertificate,
    Record.extract(:OTPCertificate, from_lib: "public_key/include/OTP-PUB-KEY.hrl")
  )

  Record.defrecordp(
    :otp_tbs_certificate,
    :OTPTBSCertificate,
    Record.extract(:OTPTBSCertificate, from_lib: "public_key/include/OTP-PUB-KEY.hrl")
  )

  Record.defrecordp(
    :otp_subject_public_key_info,
    :OTPSubjectPublicKeyInfo,
    Record.extract(:OTPSubjectPublicKeyInfo, from_lib: "public_key/include/OTP-PUB-KEY.hrl")
  )

  Record.defrecordp(
    :extension,
    :Extension,
    Record.extract(:Extension, from_lib: "public_key/include/OTP-PUB-KEY.hrl")
  )

  @token_salt "app_proxy_v1"
  @apple_nonce_oid {1, 2, 840, 113_635, 100, 8, 2}
  @aaguid_prod <<"appattest", 0, 0, 0, 0, 0, 0, 0>>
  @aaguid_dev "appattestdevelop"

  def sign_token(device_id) when is_binary(device_id) do
    Phoenix.Token.sign(CorpusWeb.Endpoint, @token_salt, device_id)
  end

  def verify_token(token) when is_binary(token) do
    Phoenix.Token.verify(CorpusWeb.Endpoint, @token_salt, token,
      max_age: Config.token_ttl_seconds()
    )
  end

  def verify_attestation(attestation_b64, key_id_b64, challenge, opts \\ []) do
    root_der = Keyword.get_lazy(opts, :root_ca_der, &apple_root_ca_der/0)
    expected_app_id = Keyword.get_lazy(opts, :app_id, &Config.app_id/0)
    allow_sandbox = Keyword.get_lazy(opts, :allow_sandbox, &Config.allow_sandbox_attest?/0)

    with {:ok, attestation_bytes} <- decode_b64(attestation_b64, :invalid_attestation),
         {:ok, key_id_bytes} <- decode_b64(key_id_b64, :invalid_key_id),
         {:ok,
          %{"fmt" => "apple-appattest", "attStmt" => %{"x5c" => x5c}, "authData" => auth_data},
          ""}
         when is_list(x5c) and is_binary(auth_data) <- decode_cbor(attestation_bytes),
         [cred_cert_der | _] <- x5c,
         :ok <- verify_cert_chain(x5c, root_der),
         client_data_hash = :crypto.hash(:sha256, challenge),
         expected_nonce = :crypto.hash(:sha256, auth_data <> client_data_hash),
         {:ok, cred_cert} <- decode_otp_cert(cred_cert_der),
         :ok <- verify_nonce_extension(cred_cert, expected_nonce),
         {:ok, pub_key_bytes} <- extract_p256_public_key(cred_cert),
         :ok <- verify_key_id(pub_key_bytes, key_id_bytes),
         {:ok, env} <-
           verify_attestation_auth_data(auth_data, expected_app_id, key_id_bytes, allow_sandbox) do
      {:ok, %{key_id: key_id_b64, public_key: pub_key_bytes, environment: env}}
    else
      {:error, _} = err -> err
      _ -> {:error, :invalid_attestation}
    end
  end

  def verify_assertion(assertion_b64, client_data_binary, stored_key, opts \\ []) do
    expected_app_id = Keyword.get_lazy(opts, :app_id, &Config.app_id/0)

    with {:ok, assertion_bytes} <- decode_b64(assertion_b64, :invalid_assertion),
         {:ok, %{"authenticatorData" => auth_data, "signature" => signature}, ""}
         when is_binary(auth_data) and is_binary(signature) <- decode_cbor(assertion_bytes),
         {:ok, counter} <- parse_assertion_auth_data(auth_data, expected_app_id),
         :ok <- verify_counter(counter, stored_key.sign_count),
         :ok <-
           verify_assertion_signature(
             auth_data,
             client_data_binary,
             signature,
             stored_key.public_key
           ) do
      {:ok, counter}
    else
      {:error, _} = err -> err
      _ -> {:error, :invalid_assertion}
    end
  end

  def verify_android_registration(spki_b64, challenge, signature_b64) do
    with {:ok, spki_der} <- decode_b64(spki_b64, :invalid_public_key),
         {:ok, sig_der} <- decode_b64(signature_b64, :invalid_signature),
         {:ok, pub_bytes} <- extract_p256_from_spki(spki_der),
         true <- :crypto.verify(:ecdsa, :sha256, challenge, sig_der, [pub_bytes, :secp256r1]) do
      device_id =
        "android:" <> Base.url_encode64(:crypto.hash(:sha256, pub_bytes), padding: false)

      {:ok, %{key_id: device_id, public_key: pub_bytes, environment: :android}}
    else
      false -> {:error, :invalid_signature}
      {:error, _} = err -> err
      _ -> {:error, :invalid_public_key}
    end
  end

  def verify_android_challenge(challenge, signature_b64, public_key_bytes) do
    with {:ok, sig_der} <- decode_b64(signature_b64, :invalid_signature),
         true <-
           :crypto.verify(:ecdsa, :sha256, challenge, sig_der, [public_key_bytes, :secp256r1]) do
      :ok
    else
      false -> {:error, :invalid_signature}
      {:error, _} = err -> err
    end
  end

  # Standard DER SubjectPublicKeyInfo header for EC P-256 (secp256r1) uncompressed point.
  @p256_spki_prefix <<0x30, 0x59, 0x30, 0x13, 0x06, 0x07, 0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x02,
                      0x01, 0x06, 0x08, 0x2A, 0x86, 0x48, 0xCE, 0x3D, 0x03, 0x01, 0x07, 0x03,
                      0x42, 0x00>>

  defp extract_p256_from_spki(<<@p256_spki_prefix, 4, _::binary-size(64)>> = der) do
    {:ok, binary_part(der, byte_size(@p256_spki_prefix), 65)}
  end

  defp extract_p256_from_spki(<<4, _::binary-size(64)>> = raw), do: {:ok, raw}
  defp extract_p256_from_spki(_), do: {:error, :unsupported_public_key}

  def apple_root_ca_der do
    path = Application.app_dir(:corpus, "priv/certs/apple_app_attest_root_ca.pem")
    [{:Certificate, der, :not_encrypted} | _] = path |> File.read!() |> :public_key.pem_decode()
    der
  end

  defp decode_b64(str, err) when is_binary(str) do
    case Base.decode64(str) do
      {:ok, bytes} -> {:ok, bytes}
      :error -> {:error, err}
    end
  end

  defp decode_b64(_, err), do: {:error, err}

  defp decode_cbor(bytes) do
    case CBOR.decode(bytes) do
      {:ok, value, rest} -> {:ok, unwrap_cbor(value), rest}
      _ -> {:error, :invalid_cbor}
    end
  end

  defp unwrap_cbor(%CBOR.Tag{value: value}), do: unwrap_cbor(value)

  defp unwrap_cbor(map) when is_map(map),
    do: Map.new(map, fn {k, v} -> {unwrap_cbor(k), unwrap_cbor(v)} end)

  defp unwrap_cbor(list) when is_list(list), do: Enum.map(list, &unwrap_cbor/1)
  defp unwrap_cbor(other), do: other

  defp verify_cert_chain(x5c, root_der) when is_list(x5c) and length(x5c) >= 1 do
    # pkix_path_validation expects certificates ordered from issuer down to leaf.
    chain = Enum.reverse(x5c)

    verify_fun = fn
      _cert, {:extension, _ext}, user_state -> {:valid, user_state}
      _cert, :valid, user_state -> {:valid, user_state}
      _cert, :valid_peer, user_state -> {:valid, user_state}
      _cert, {:bad_cert, reason}, _user_state -> {:fail, reason}
    end

    case :public_key.pkix_path_validation(root_der, chain, verify_fun: {verify_fun, nil}) do
      {:ok, _} -> :ok
      {:error, {:bad_cert, reason}} -> {:error, {:cert_chain_invalid, reason}}
    end
  end

  defp verify_cert_chain(_, _), do: {:error, :empty_cert_chain}

  defp decode_otp_cert(der) do
    {:ok, :public_key.pkix_decode_cert(der, :otp)}
  rescue
    _ -> {:error, :invalid_certificate}
  end

  defp verify_nonce_extension(cred_cert, expected_nonce) do
    tbs = otp_certificate(cred_cert, :tbsCertificate)
    extensions = otp_tbs_certificate(tbs, :extensions)

    with ext when ext != nil <-
           Enum.find(extensions, &(extension(&1, :extnID) == @apple_nonce_oid)),
         ext_value when is_binary(ext_value) <- extension(ext, :extnValue),
         {:ok, ^expected_nonce} <- parse_apple_nonce_asn1(ext_value) do
      :ok
    else
      _ -> {:error, :nonce_mismatch}
    end
  end

  # Apple OID 1.2.840.113635.100.8.2 encodes SEQUENCE { [1] EXPLICIT OCTET STRING }.
  defp parse_apple_nonce_asn1(bytes) do
    with {:ok, 0x30, seq_body, <<>>} <- read_der_tlv(bytes),
         {:ok, 0xA1, tagged_body, <<>>} <- read_der_tlv(seq_body),
         {:ok, 0x04, nonce, <<>>} <- read_der_tlv(tagged_body) do
      {:ok, nonce}
    else
      _ -> {:error, :invalid_nonce_extension}
    end
  end

  defp read_der_tlv(<<tag, len, rest::binary>>) when len < 128 do
    if byte_size(rest) >= len do
      <<val::binary-size(^len), tail::binary>> = rest
      {:ok, tag, val, tail}
    else
      :error
    end
  end

  defp read_der_tlv(<<tag, 0x81, len, rest::binary>>) do
    if byte_size(rest) >= len do
      <<val::binary-size(^len), tail::binary>> = rest
      {:ok, tag, val, tail}
    else
      :error
    end
  end

  defp read_der_tlv(_), do: :error

  defp extract_p256_public_key(cred_cert) do
    tbs = otp_certificate(cred_cert, :tbsCertificate)
    spki = otp_tbs_certificate(tbs, :subjectPublicKeyInfo)

    case otp_subject_public_key_info(spki, :subjectPublicKey) do
      {:ECPoint, <<4, _::binary-size(64)>> = pub_key} -> {:ok, pub_key}
      _ -> {:error, :unsupported_public_key}
    end
  end

  defp verify_key_id(pub_key_bytes, key_id_bytes) do
    if :crypto.hash(:sha256, pub_key_bytes) == key_id_bytes do
      :ok
    else
      {:error, :key_id_mismatch}
    end
  end

  defp verify_attestation_auth_data(
         <<rp_id_hash::binary-size(32), _flags::8, sign_count::unsigned-big-32,
           aaguid::binary-size(16), cred_id_len::unsigned-big-16, rest::binary>>,
         expected_app_id,
         key_id_bytes,
         allow_sandbox
       ) do
    expected_rp_hash = :crypto.hash(:sha256, expected_app_id)

    cond do
      rp_id_hash != expected_rp_hash ->
        {:error, :app_id_mismatch}

      sign_count != 0 ->
        {:error, :invalid_initial_sign_count}

      byte_size(rest) < cred_id_len ->
        {:error, :truncated_auth_data}

      binary_part(rest, 0, cred_id_len) != key_id_bytes ->
        {:error, :credential_id_mismatch}

      aaguid == @aaguid_prod ->
        {:ok, :production}

      aaguid == @aaguid_dev and allow_sandbox ->
        {:ok, :sandbox}

      true ->
        {:error, :invalid_aaguid}
    end
  end

  defp verify_attestation_auth_data(_, _, _, _), do: {:error, :invalid_auth_data}

  defp parse_assertion_auth_data(
         <<rp_id_hash::binary-size(32), _flags::8, counter::unsigned-big-32, _rest::binary>>,
         expected_app_id
       ) do
    if rp_id_hash == :crypto.hash(:sha256, expected_app_id) do
      {:ok, counter}
    else
      {:error, :app_id_mismatch}
    end
  end

  defp parse_assertion_auth_data(_, _), do: {:error, :invalid_auth_data}

  defp verify_counter(counter, stored_count) when counter > stored_count, do: :ok
  defp verify_counter(_, _), do: {:error, :replay_detected}

  defp verify_assertion_signature(auth_data, client_data_binary, signature, public_key_bytes) do
    client_data_hash = :crypto.hash(:sha256, client_data_binary)
    nonce = :crypto.hash(:sha256, auth_data <> client_data_hash)

    if :crypto.verify(:ecdsa, :sha256, nonce, signature, [public_key_bytes, :secp256r1]) do
      :ok
    else
      {:error, :invalid_signature}
    end
  end
end
