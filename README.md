# LifeSync

Give an old Android phone a second life as a private backup vault. No cloud account, root or subscription.

**Experimental v0.1.0**: upload and download files in a browser, protect the API with a per-run access key, and store identical file contents only once using SHA-256. Multiple filenames referring to identical bytes share the same stored object. Files remain on the server. Python standard library only.

## Run locally (Python 3.10+)

```sh
python lifesync.py
```

Open http://127.0.0.1:8765 and enter the key printed in the terminal. Data lives under `~/.lifesync`. The maximum individual upload is 512 MiB. Stop with Ctrl+C.

## Android (experimental, not yet device-tested)

Install [Termux](https://github.com/termux/termux-app) from an official distribution channel. In Termux, run `pkg install python`, then copy this project's files into Termux's private home directory and run the same command. For a trusted HTTPS LAN, provide a certificate and key whose identity is trusted by the clients:

```sh
python lifesync.py --host 0.0.0.0 --cert server.crt --key server.key
```

Open https://PHONE_IP:8765 from your other device. Configure the certificate to cover that address or hostname. Don't forward this port to the Internet. An explicit `--allow-insecure-lan` option is available for isolated test networks, **not** everyday use (the files and key are transmitted in plaintext). Keep the phone powered safely and monitor its battery condition. Android may stop background processes; continuous operation is not guaranteed.

## Tests

```sh
python -m unittest -v
```

## Android app (experimental)

The native Android client is in [android/](android/README.md). It can queue selected files and periodically back up a chosen folder to the existing server. Download the debug APK from the **Android** GitHub Actions runs. A native Android server is not included yet.

## Limitations and roadmap

The server is a file vault, not a two-way synchronization engine. The server uses an access key shared by authorized clients; no per-user accounts, encryption at rest, resumable transfers, quota enforcement, or recovery verification yet. Large browser downloads may consume significant memory. Use only on a trusted network; do not expose this experimental server to the Internet. Keep an independent copy of important files. Back up the entire data directory when the server is stopped.

Planned: native Android server, signed Android releases, restore UI, resumable transfers, mobile-friendly photo browsing, multiple device accounts, and encrypted storage.

## License

MIT.
