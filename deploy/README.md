# Run your own server

Enzign Archive runs on a NAS, home server or spare computer with
[Docker](https://docs.docker.com/engine/install/) and Docker Compose, on 64-bit
Intel, AMD or ARM. Your audio stays where it is.

## Install

1. **Get two files.** On the server, make a folder for them:

   ```sh
   mkdir -p enzign-archive && cd enzign-archive
   base=https://raw.githubusercontent.com/ensignenterprises/enzign-audio/main/deploy
   curl -fsSLO "$base/compose.yaml" && curl -fsSL "$base/.env.example" -o .env
   ```

2. **Fill in `.env`.** Each setting is explained in the file. The ones to change:

   | Setting | What to put there |
   | --- | --- |
   | `LAN_IP` | The server's address on your home network. Reserve it in your router so it doesn't change. |
   | `APP_UID`, `APP_GID` | The user the server runs as. `id -u` and `id -g` print yours. |
   | `ENZIGN_DATA` | An empty folder on a local disk, for the server's own data. |
   | `LIBRARY_SHARE` | The folder that holds your audio. |
   | `LIBRARY_ROOTS` | Which folders in it are music and which are audiobooks or stories. |
   | `OWNER_NAME` | Your name, for the first profile. |

3. **Make the data folder,** using the same values:

   ```sh
   sudo install -d -m 700 -o APP_UID -g APP_GID ENZIGN_DATA
   ```

4. **Start it.** `docker compose up -d`, then `docker compose ps`. It is ready
   when the service says `healthy`. The first scan of a large library takes a
   while; you can start using the app meanwhile.

5. **Connect your phone.** On your home Wi-Fi, with `OWNER_NAME` as the profile:

   ```sh
   docker compose exec server enzign-audio pair -profile "OWNER_NAME"
   ```

   In the app choose **Connect to your server** and scan the code. This also
   lets the phone connect away from home, so the server asks you to approve it:
   `docker compose exec server enzign-audio devices` lists it with its ID, and
   `docker compose exec server enzign-audio approve DEVICE-ID` lets it in. Add
   `-home-only` to the pairing command for home use alone, which needs no
   approval.

   After that, invite everyone else from the app: **More > Household**.

If the server doesn't come back after a reboot because its disks or network
start late, run `sudo bash nas-update.sh --boot-job` once, with
[`nas-update.sh`](nas-update.sh) from this folder. It adds a job that waits for
them, starts the server and checks that it can be reached. The server keeps
running meanwhile. Run it again after `.env` changes, or to get a newer job.

## Update

When a new version is out, an admin sees **Update** on the app's home page and
under **More > Updates**. One tap downloads it, checks that this project signed
it, backs up the database and restarts the server. If the new version doesn't
work, the server goes back to the old one by itself. Your phone's app store
updates the app; on Android the same button starts that too.

A second container, the updater, does this. It needs control of Docker on this
machine, which the server itself never gets. `COMPOSE_PROFILES=updates` in `.env`
turns it on. To turn it off, clear that line and run
`docker compose rm -sf updater`.

**If you installed the server before it had an updater,** add it once, in the
server's folder:

1. Get the new Compose file and see what differs from yours:

   ```sh
   curl -fsSL https://raw.githubusercontent.com/ensignenterprises/enzign-audio/main/deploy/compose.yaml -o compose.new.yaml
   diff compose.yaml compose.new.yaml
   ```

2. If you changed your `compose.yaml` yourself, copy those changes into
   `compose.new.yaml`. Otherwise the server starts without them.

3. Use the new file, keep the old one, and turn the updater on:

   ```sh
   cp compose.yaml compose.old.yaml && mv compose.new.yaml compose.yaml
   echo 'COMPOSE_PROFILES=updates' >> .env
   docker compose pull && docker compose up -d
   ```

`IMAGE` in `.env` picks the channel: `:stable` for releases, `:beta` for every
change, or a version such as `:1.0.0` to stay on one without updates. To update
by hand, run `docker compose pull && docker compose up -d`. The server also
copies its database before an upgrade and puts it back if that fails.

Each update keeps a copy of the database as `backups/before-update-*.db` in your
data folder, three at most. After an update that was undone, the database it had
changed is `backups/undone-update.db`. `docker compose logs updater` shows what
the updater did.

## Back up

```sh
docker compose exec server enzign-audio backup
```

This works while the server runs. It writes a file to `backups` in your data
folder with your profiles, playlists, favorites, listening places, highlights
and paired devices. Copy it to another device and keep it private, because it
holds the server's identity. Back up your audio and books separately.

To go back to a backup, stop the server, restore and start again:

```sh
docker compose stop server
docker compose run --rm server restore /data/backups/FILE
docker compose up -d
```

On a new machine, install the server and start it once. Then put the backup
where the server can read it, with the values from `.env`, and restore it the
same way:

```sh
sudo install -d -m 700 -o APP_UID -g APP_GID ENZIGN_DATA/backups
sudo install -m 600 -o APP_UID -g APP_GID FILE ENZIGN_DATA/backups/
```

Paired devices find the new machine only if it has the old one's address.

## More settings

- **Share ebooks:** set `EBOOK_DIR` in `.env` to a folder of TXT, EPUB and PDF
  files under `/library`, such as `/library/Books`. Everyone you invite can read
  everything in it.
- **Uploads from the apps:** admins can add files. `MEMBER_UPLOADS=true` lets
  everyone. `APP_UID` needs write access to the library folders.
- **Away from home:** on by default, through an encrypted tunnel that can use
  Tailscale's public relays. `REMOTE=false` turns it off. You can
  [run your own relay](../docs/architecture.md#self-hosted-relay).
- **Check the image's signature** with [Cosign](https://docs.sigstore.dev):

  ```sh
  cosign verify ghcr.io/ensignenterprises/enzign-archive:stable \
    --certificate-oidc-issuer https://token.actions.githubusercontent.com \
    --certificate-identity-regexp '^https://github.com/ensignenterprises/enzign-audio/\.github/workflows/server-release\.yml@refs/(heads/main|tags/v[0-9.]+)$'
  ```

- **Build the image yourself:** run `mise run deploy:image` in a copy of this
  repository and set `IMAGE=enzign-archive:local`.

How the server works, and moving from Local Audio:
[docs/architecture.md](../docs/architecture.md#running-in-docker).
