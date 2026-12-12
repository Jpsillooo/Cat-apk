# Michi 🐾 — un gatito que vive en tu tableta

**Michi** es una mascota virtual para Android (Kotlin) pensada para tabletas: un gato atigrado
en pixel art que pasea, corre, salta, se sienta, se estira, juega con sus patitas y se acurruca
a dormir **por encima de cualquier app**, sin molestarte mientras trabajas.

![Animaciones de Michi](docs/animaciones.gif)

## Qué hace

- **Vive por su cuenta**: anda y corre por la parte inferior de la pantalla (justo encima de la
  barra de navegación o de la barra de tareas), se para a mirar, se sienta a lamerse la patita,
  juega, se estira y, cuando se cansa, busca un borde de la pantalla para hacerse una bola y dormir.
- **Tiene energía**: se cansa al moverse y la recupera durmiendo. Por la noche (de 23:00 a 7:00)
  está más dormilón. Si apagas la pantalla un rato, al volver te lo encontrarás echando la siesta.
- **Reacciona a tus toques** (solo sobre el gato; el resto de la pantalla funciona como siempre):

  | Gesto | Reacción |
  |---|---|
  | Toque | Se pone contento y juega con las patitas, o se estira. Si dormía, se despierta. |
  | Doble toque | Salta. Si está sentado se acurruca a dormir; si duerme, se despierta. |
  | Arrastrar / mantener pulsado | Lo coges en brazos y lo llevas a donde quieras. |
  | Soltar o lanzar | Cae con gravedad, rebota en los laterales y aterriza con suavidad. |

- **Gira con la tableta**: en vertical y en horizontal recalcula la zona visible y mantiene al gato
  dentro, en la misma posición relativa.
- **Ligero con la batería**: solo pide fotogramas al ritmo de la pantalla mientras se mueve; quieto
  o dormido se despierta únicamente cuando cambia de fotograma (unas pocas veces por segundo), y
  con la pantalla apagada se detiene del todo.

## Instalar

### Opción 1: descargar el APK ya compilado

Cada `push` compila la app con GitHub Actions (flujo [`Compilar APK`](.github/workflows/android.yml)).

1. Entra en la pestaña **Actions** del repositorio y abre la última ejecución correcta.
2. Descarga el artefacto **Michi-apk** (es un `.zip` con `Michi.apk` y `Michi-debug.apk`).
3. Copia `Michi.apk` a la tableta e instálalo (tendrás que permitir «Instalar apps desconocidas»).

> `Michi.apk` es la versión optimizada; está firmada con la clave de depuración para que puedas
> instalarla directamente. Si vas a publicarla, configura tu propia clave en `app/build.gradle.kts`.

### Opción 2: compilar tú mismo

Requisitos: JDK 17 y el SDK de Android (lo más cómodo es Android Studio).

```bash
./gradlew assembleDebug
```

El APK queda en `app/build/outputs/apk/debug/app-debug.apk`. Con la tableta conectada por USB:

```bash
./gradlew installDebug
```

## Primer uso

1. Abre **Michi**.
2. Pulsa **Conceder permiso** y activa «Mostrar sobre otras apps» (`SYSTEM_ALERT_WINDOW`).
3. Vuelve y pulsa **Soltar a Michi**. En Android 13+ te pedirá permiso para la notificación.
4. Ajusta el **tamaño** (50–200 %) y la **velocidad** (50–200 %); los cambios se aplican en vivo.

Para guardar al gato: botón **Guardar a Michi** en la app o la acción de la notificación.

## Cómo está hecho

```
app/src/main/
├── AndroidManifest.xml          Permisos y servicio en primer plano (specialUse)
├── java/com/catapk/michi/
│   ├── SettingsActivity.kt      Pantalla de ajustes: permiso, soltar/guardar, tamaño y velocidad
│   ├── PetService.kt            Servicio en primer plano: crea la ventana, notificación,
│   │                            pantalla encendida/apagada, rotación y cambios de ajustes
│   ├── CatController.kt         Cerebro del gato: estados, energía, física, toques y ventana
│   ├── CatSprites.kt            Recorte de la hoja de sprites y coreografía de cada animación
│   ├── PetView.kt               Vista que dibuja el fotograma actual (volteado si mira a la izquierda)
│   ├── CatPreviewView.kt        Vista previa animada en la pantalla de ajustes
│   └── PetPrefs.kt              Preferencias compartidas
└── res/drawable-nodpi/cat_sprite_sheet.png   Hoja de sprites
```

### Ventana superpuesta

- `TYPE_APPLICATION_OVERLAY` con `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL`: la ventana nunca
  roba el foco ni el teclado, y **los toques fuera del gato pasan a la app de debajo**.
- La ventana mide **exactamente lo que mide el gato** en la animación actual (la caja que envuelve
  sus fotogramas, sin el fondo transparente) y se mueve con `updateViewLayout`.
- En Android 11+ la ventana se crea desde un *window context* y los límites salen de
  `WindowMetrics` restando barras del sistema y recortes de pantalla; en versiones anteriores se
  usan las métricas reales de la pantalla.

### Hoja de sprites

PNG transparente en cuadrícula de **4 columnas × 8 filas** (32 sprites mirando a la derecha).
Cada fila es una animación, en este orden:

| Fila | Animación |
|---|---|
| 1 | Quieto y parpadeando |
| 2 | Andando |
| 3 | Corriendo |
| 4 | Sentado |
| 5 | Durmiendo |
| 6 | Saltando |
| 7 | Jugando con las patitas |
| 8 | Estirándose |

Al arrancar, `CatSprites` recorta cada celda, calcula la caja común de cada fila ignorando los
píxeles transparentes y alinea todos los fotogramas por la línea de los pies, así no hay saltos
entre fotogramas. Cuando el gato mira a la izquierda el sprite se voltea en horizontal.

Las secuencias (`Clips`) no son bucles mecánicos de 4 fotogramas: repiten fotogramas, hacen ida y
vuelta y mantienen algunos más tiempo (un parpadeo dura ~130 ms; la respiración al dormir, ~600 ms).

**¿Quieres otro gato?** Sustituye `cat_sprite_sheet.png` por otra hoja con la misma disposición
(4 × 8, fondo transparente, mirando a la derecha). El tamaño de la imagen da igual.

## Requisitos

- Android 8.0 (API 26) o superior. Optimizado para tabletas; funciona también en teléfonos.
- Permisos: `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` y
  `POST_NOTIFICATIONS` (Android 13+).
