# GlowJob user guide (Android)

## First start

1. **Before you start.** GlowJob's AI backgrounds use models licensed under CreativeML OpenRAIL-M. The first
   screen lists its use restrictions; tap **I agree** to continue (**Licences** shows every licence first).
2. **Models.** GlowJob needs AI models on the phone (about 2.8 GB on phones with NPU programs, 1.9 GB otherwise).
   With Wi-Fi they download by themselves; the chip in the top right shows **Downloading N%**. The download keeps
   going when you leave the app, picks up where it stopped after a dropped connection, and checks every file.
   - No Wi-Fi? Open **Setup** (tap the chip) and tick **Use mobile data too**.
   - Allow notifications to see the progress outside the app.
3. When the chip shows **NPU ready** (or **CPU mode**), you're set.

## The editing screen

The photo is at the top, the settings in four tabs below, the actions at the bottom.

- **Pick a photo** (or **Photo** at the top) opens your gallery. You can also share a photo to GlowJob from
  another app, or open it with GlowJob.
- Tap the photo to zoom. After processing, **hold** it to compare with the original.

### Mode – what to do

| Mode | Result |
|---|---|
| **Relight** | New, virtual 3-D light on your photo. Colours and background stay. Quick. |
| **New background** | Your subject exactly as shot, on an AI scene or your own picture. |
| **Relight + background** | AI scene, and your subject relit to match it. |
| **Cut-out** | Transparent PNG of the subject. |
| **Cut-out + upscale** | Transparent PNG, 2–4× bigger. |
| **Upscale** | The whole photo 2–4× bigger and sharper. |
| **Portrait** | Background blur that grows with distance, round bokeh; subject sharp. **Effect** tab: Strength, Bokeh. |
| **Motion blur** | Pan (streaks in one direction) or Zoom burst behind a sharp subject. **Effect** tab: Strength, Style, Direction. |
| **Colour pop** | Subject in colour, background black-and-white. **Effect** tab: Strength (past the middle the background also dims). |
| **Tilt-shift** | Miniature look: sharp band, blur above and below that follows depth, richer colour. **Effect** tab: Strength, Focus (height of the sharp band). |
| **Eraser** | Paint over things you don't want; the AI fills the gap. |

### Brush (Eraser)

Paint with one finger over what should go (a person in the back, a bin, a wire), with a little margin. **Brush**
sets the size, **Un-paint** takes paint away, **Undo** and **Clear** do what they say. Tap **Erase**: only the
painted area changes, every other pixel stays as shot. To remove more, tap **⤷ Edit result** and paint again.
The eraser runs on the Hexagon NPU on phones with NPU programs, otherwise on the CPU (a second or two).

### Light

- **Looks** (Warm bedroom, Golden hour, Studio, Neon night, …) set the colour and mood of the light.
- **Light direction:** tap a spot in the square; the glow shows where the light comes from. The middle means
  soft, all-round light.
- **Effect** – how strong the new light is. **Softness** – how soft its shadows are.
- In **Relight + background**: **3-D** lights the subject with the virtual light (predictable, keeps detail),
  **IC-Light** lets the AI relight the subject (more natural blend, can change details).
- With your own background picture, the light's direction and colour come from that picture.

### Scene (new-background modes)

- **AI scene** or **Your picture** at the top.
- **AI scene:** pick a place tile (Rooftop, City street, Beach, …), or type your own place under the tiles.
  **Auto** lets the look decide.
- **Detail:** **Fast · 512** or **Fine · 768** (finer, slower; NPU phones only).
- **Variation:** each number gives a different scene for the same settings; **New** picks another.
- **Advanced:** steps, guidance, the variation number, your own light prompt, the negative prompt, and the full
  prompt GlowJob sends to the AI.
- **Your picture:** your subject goes in front of it – as shot (New background) or relit to match it
  (Relight + background).

### Output

- **Upscale:** Off, 2× or 4× (sharpens the AI scene before it is scaled to photo size).
- **Max size:** 2K, 4K or Full – the long side of the photo that is processed.
- The log of recent jobs.

### Actions

- **Preview** – a quick, smaller result to check the settings.
- **4 variations** – four different AI scenes; tap one to keep its variation number.
- **Process** – the full-size result. It is saved to **Pictures/GlowJob**.
- **Cancel** stops the job.

After processing: **Share**, **Open in…** (edit it in another app), or **⤷ Edit result** to keep working on the
result (for example relight it again or cut it out).

## Setup

Tap the chip in the top right.

- **Download models** – progress, **Use mobile data too**, **Stop download**, **Check for updates**.
- **Import models…** – without internet: copy the GlowJob install package folder to the phone (USB, SD card or
  cloud), tap Import models and pick the folder. Only the models for your phone's chip are copied.
- **Chip** – your phone's chip and whether GlowJob has NPU programs for it.
- The list of models and their status.
- **Request NPU support for …** (Snapdragon phones without NPU programs) – opens a pre-filled GitHub request
  with your chip, phone model, Android version and RAM. You need a GitHub account to send it.
- **Licences & terms** – GlowJob's licence and every model's licence.

## CPU mode

Phones without NPU programs for their chip run everything on the CPU: cut-out, Relight and Upscale stay quick, AI
backgrounds take several minutes and use Detail 512. GlowJob asks once whether you want to request NPU programs
for your chip.

## Privacy

Photos are processed on the phone and never uploaded. The only network use is the model download from
huggingface.co, which sees your IP address like any download. A GitHub request is sent only if you send it
yourself, and it contains only the details shown in it.

## Troubleshooting

- **"Waiting for Wi-Fi"** – connect to Wi-Fi or tick **Use mobile data too** in Setup.
- **"Not enough space"** – the download needs its size plus 300 MB free.
- **A file is damaged (checksum mismatch)** – tap **Download** in Setup to fetch it again.
- **The app closes during an AI background** – the phone ran out of memory; close other apps, or use Fast · 512.
- **Results look off** – try another variation, lower Effect, or 3-D instead of IC-Light.
