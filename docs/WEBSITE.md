# About this website

These pages are the guides in the `docs/` folder. [Zensical](https://zensical.org) turns them into this site, and GitHub
Pages publishes it for free. The guides stay normal `.md` files, readable on GitHub too.

## How it is published

Every push to `main` of the public repository runs `.github/workflows/website.yml`: it builds the site and publishes it. In
any other copy of the repository the job is skipped, so a private copy is never published by accident.

**Once, for the public repository:** on GitHub open Settings, Pages, and under "Build and deployment" set **Source** to
**GitHub Actions**. To take the site down again: the same page, "Unpublish site".

Everybody can read the site, so what must stay private doesn't belong in `docs/`.

## Changing it

- **Text:** edit the `.md` file.
- **New page:** add the file to `docs/` and to the menu in `zensical.toml`.
- **Colours:** `docs/assets/site.css`.

Look at it on your own computer first (needs Python):

```bash
python3 -m venv /tmp/site && /tmp/site/bin/pip install -r docs/assets/requirements.txt
/tmp/site/bin/zensical serve                 # then open http://localhost:8000
```

In your own copy, change the addresses at the top of `zensical.toml` and the repository name in the workflow.
