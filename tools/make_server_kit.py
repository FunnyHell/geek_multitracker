"""Собирает комплект для сервера друга: build/yearbook-server-<дата>.tar.gz (папка с setup.sh и готовым .env).

Общие ключи берутся из local.properties или переменных окружения; в репозиторий и в вывод они не попадают.
Запуск: python tools/make_server_kit.py [--domain example.org]
"""
import argparse
import datetime
import io
import os
import pathlib
import sys
import tarfile

ROOT = pathlib.Path(__file__).resolve().parent.parent
# Переменная сервера -> (ключ local.properties, переменная окружения): те же имена, что у generateBuiltInKeys.
KEYS = {
    "TMDB_API_KEY": ("yearbook.tmdb.apiKey", "YEARBOOK_TMDB_API_KEY"),
    "RAWG_API_KEY": ("yearbook.rawg.apiKey", "YEARBOOK_RAWG_API_KEY"),
    "SPOTIFY_CLIENT_ID": ("yearbook.spotify.clientId", "YEARBOOK_SPOTIFY_CLIENT_ID"),
    "MAL_CLIENT_ID": ("yearbook.mal.clientId", "YEARBOOK_MAL_CLIENT_ID"),
}


def local_properties():
    path = ROOT / "local.properties"
    if not path.exists():
        return {}
    lines = (line.strip() for line in path.read_text(encoding="utf-8").splitlines())
    pairs = (line.split("=", 1) for line in lines if "=" in line and not line.startswith("#"))
    return {k.strip(): v.strip() for k, v in pairs}


def main():
    sys.stdout.reconfigure(encoding="utf-8")
    parser = argparse.ArgumentParser()
    parser.add_argument("--domain", default="")
    domain = parser.parse_args().domain
    props = local_properties()
    keys = {name: props.get(prop) or os.environ.get(env, "") for name, (prop, env) in KEYS.items()}
    env = {
        "YEARBOOK_DOMAIN": domain,
        "RELAY_REGISTRATION": "open",
        "RELAY_RETENTION_DAYS": "120",
        "RELAY_MAX_BLOB_MB": "8",
        **keys,
    }

    kit = ROOT / "deploy" / "kit"
    files = {name: (kit / name).read_bytes() for name in ("README.txt", "setup.sh", "docker-compose.yml")}
    files["Caddyfile"] = (ROOT / "deploy" / "Caddyfile").read_bytes()
    files[".env"] = "".join(f"{k}={v}\n" for k, v in env.items()).encode()
    modes = {"setup.sh": 0o755, ".env": 0o600}

    now = datetime.datetime.now()
    out = ROOT / "build" / f"yearbook-server-{now:%Y%m%d}.tar.gz"
    out.parent.mkdir(exist_ok=True)
    with tarfile.open(out, "w:gz") as tar:
        folder = tarfile.TarInfo("yearbook-server")
        folder.type, folder.mode, folder.mtime = tarfile.DIRTYPE, 0o755, int(now.timestamp())
        tar.addfile(folder)
        for name, data in files.items():
            data = data.replace(b"\r\n", b"\n")  # комплект уедет на Linux
            info = tarfile.TarInfo(f"yearbook-server/{name}")
            info.size, info.mode, info.mtime = len(data), modes.get(name, 0o644), int(now.timestamp())
            tar.addfile(info, io.BytesIO(data))
    print(out)
    for name, value in keys.items():
        print(f"  {name}: {'есть' if value else 'НЕТ, добавьте ' + KEYS[name][0] + ' в local.properties'}")


if __name__ == "__main__":
    main()
