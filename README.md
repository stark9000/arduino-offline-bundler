# Arduino Offline Bundler

Clone a fully working Arduino development environment from one Windows PC and deploy it to others — **completely offline**.

Built for classrooms, labs, and workshops where dozens of PCs need an identical Arduino setup (IDE, board cores, libraries, USB drivers) but reliable internet access can't be guaranteed on every machine.

---

## The Problem

Setting up Arduino on a PC normally means downloading the IDE, installing board cores through the boards manager, grabbing libraries one by one, and installing USB-to-serial drivers (CH340, FTDI, CP210x, USBasp...) — all of which assume a live internet connection. On offline or bandwidth-limited networks, repeating this across many machines is slow and error-prone.

This tool flips that around: scan a PC that *already* has everything working, package exactly what's needed into a single file, and deploy that file to as many target PCs as you like — no downloads, no internet, no manual driver hunting.

## Features

- **Smart scanning** — automatically detects the Arduino IDE/CLI install, board cores, user libraries, Arduino15 config, and common USB drivers (CH340/CH341, FTDI, CP210x, USBasp/libusbK) already present on the source PC.
- **Organized selection** — detected items are grouped into Arduino Setup, Libraries, and Drivers tabs, each with its own "Select All" and live, non-blocking size estimates.
- **Single-file bundles** — everything gets compressed into one `.7z` archive (LZMA2, no external 7-Zip install required) instead of a loose folder tree, so a bundle is one file to copy onto a USB stick or network share.
- **Instant bundle inspection** — a lightweight sidecar manifest lets you see exactly what's inside a bundle the moment you load it, without extracting anything.
- **Deferred extraction** — the archive itself is only decompressed at the moment you actually deploy, keeping the review step fast regardless of bundle size.
- **Flexible deployment** — restore items to their exact original file paths on the target PC, or redirect the whole bundle into a custom folder for inspection without touching the live Arduino install.
- **Driver installation included** — `.inf` driver packages are installed silently via `pnputil`, and `.exe` installers are run with common silent-install flags automatically.
- **Skip existing files** — optionally avoid re-copying or overwriting anything already present on the target machine.
- **Responsive throughout** — scanning, compressing, extracting, and deploying all run on background threads with live progress and clean cancellation, so the UI never locks up.

## How It Works

**On the source PC (Bundle tab):**
1. Scan — the tool walks known Arduino install locations, the user's library folder, and the Windows driver store.
2. Review — check/uncheck exactly what you want included, organized across three tabs.
3. Bundle — selected items are copied, manifested, and compressed into a single `.7z` file.

**On each target PC (Deploy tab):**
1. Load — point the tool at the `.7z` bundle (from USB or a network share); its contents list instantly.
2. Review — check/uncheck what to deploy, organize by tab, optionally skip files that already exist.
3. Deploy — copy everything to its original location (or a custom folder) and silently install any selected drivers.

## Requirements

- Windows
- Java 8 or later

## Tech Stack

Java 8 (Swing/NetBeans), Apache Commons Compress (7z/LZMA2), Windows `pnputil` for driver installation.
