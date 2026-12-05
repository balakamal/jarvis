import os
from PIL import Image, ImageDraw

DENSITIES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}

BASE_RES_DIR = os.path.join("android", "app", "src", "main", "res")


def draw_jarvis_icon(size: int, round_mask: bool = False) -> Image.Image:
    img = Image.new("RGBA", (size, size), (10, 14, 23, 255))
    draw = ImageDraw.Draw(img)

    cx, cy = size // 2, size // 2
    r_outer = int(size * 0.40)
    r_mid = int(size * 0.27)
    r_core = int(size * 0.13)

    # Outer arc-reactor ring
    draw.ellipse(
        (cx - r_outer, cy - r_outer, cx + r_outer, cy + r_outer),
        outline=(56, 189, 248, 255),
        width=max(2, size // 18),
    )
    # Middle ring
    draw.ellipse(
        (cx - r_mid, cy - r_mid, cx + r_mid, cy + r_mid),
        outline=(14, 165, 233, 220),
        width=max(2, size // 24),
    )
    # Glowing core
    draw.ellipse(
        (cx - r_core, cy - r_core, cx + r_core, cy + r_core),
        fill=(125, 211, 252, 255),
    )

    if round_mask:
        mask = Image.new("L", (size, size), 0)
        ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
        rounded = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        rounded.paste(img, (0, 0), mask)
        return rounded

    return img


def main() -> None:
    for folder, size in DENSITIES.items():
        out_dir = os.path.join(BASE_RES_DIR, folder)
        os.makedirs(out_dir, exist_ok=True)
        draw_jarvis_icon(size, round_mask=False).save(os.path.join(out_dir, "ic_launcher.png"))
        draw_jarvis_icon(size, round_mask=True).save(os.path.join(out_dir, "ic_launcher_round.png"))
    print("Generated Jarvis launcher icons successfully.")


if __name__ == "__main__":
    main()
