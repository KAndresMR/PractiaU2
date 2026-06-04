from pathlib import Path
import shutil

NORMAL_DIR = Path("dataset/chest_xray/train/NORMAL")

OUTPUT_DIR = Path("imagenes_practica")
OUTPUT_DIR.mkdir(exist_ok=True)

imagenes = sorted(
    [f for f in NORMAL_DIR.iterdir()
     if f.suffix.lower() in [".jpg", ".jpeg", ".png"]]
)

# Elegimos imágenes distribuidas en el dataset
seleccionadas = [
    imagenes[0],
    imagenes[len(imagenes)//2],
    imagenes[-1]
]

for i, img in enumerate(seleccionadas, start=1):
    destino = OUTPUT_DIR / f"radiografia_{i}{img.suffix}"
    shutil.copy2(img, destino)
    print(f"Copiada: {img.name}")

print("\nListo.")