# Michi 🐾 — un gatito que vive en tu móvil o tableta

**Michi** es una mascota virtual para Android (Kotlin) pensada tanto para **teléfonos** como para
**tabletas**: un gato atigrado en pixel art que pasea, trepa por las paredes, camina por el techo,
corre, salta, ronronea con tus caricias, juega con sus juguetes y se acurruca a dormir **por encima
de cualquier app**, sin molestarte mientras usas el dispositivo.

![Animaciones de Michi](docs/animaciones.gif)

## Qué hace

- **Toda la pantalla es suya (estilo Shimeji)**: recorre las cuatro superficies de la zona visible
  (suelo, pared izquierda, pared derecha y techo), esquivando barras del sistema, recortes de cámara
  y la barra de tareas de las tabletas. Trepa por las esquinas, pasa al techo, se detiene a descansar
  en cualquier borde, se suelta para caer o salta en diagonal entre paredes y suelo. Da más peso al
  suelo para resultar natural y no estorbar, y al dormir prefiere el suelo y las esquinas. Puedes
  limitarlo al borde inferior desactivando **«Explorar toda la pantalla»** en los ajustes.
- **Adaptado a móvil y tableta**: el tamaño por defecto se ajusta al ancho más pequeño de la pantalla
  (más contenido en teléfonos, 110 dp base en tabletas), la rotación mantiene al gato pegado a la
  misma superficie y posición relativa, y en móviles en horizontal respeta la barra de navegación
  lateral y el recorte de cámara.
- **Tiene energía**: se cansa al moverse y la recupera durmiendo. Por la noche (de 23:00 a 7:00)
  está más dormilón. Si apagas la pantalla un rato, al volver te lo encontrarás echando la siesta.
- **Reacciona a tus gestos** (solo sobre el gato; el resto de la pantalla funciona como siempre):

  | Gesto | Reacción |
  |---|---|
  | Deslizar despacio sobre el gato | **Acariciar**: se sienta, cierra los ojos (o ronronea con la segunda hoja) y suben pequeños corazones. Si sigues acariciando unos segundos, se tumba a dormir. Si estaba en una pared o en el techo, baja primero al suelo. |
  | Acariciar la cabeza (tercio delantero) | Levanta la mirada contento mientras le salen corazones. |
  | Mantener pulsado (~0,4 s) o deslizar rápido | **Coger en brazos**: lo mueves por la pantalla y puedes lanzarlo. Si lo sueltas pegado a una pared o al techo, se agarra; en medio de la pantalla cae con gravedad (un lanzamiento muy fuerte lo asusta si está la segunda hoja). |
  | Toque | Se pone contento y juega con las patitas, o se estira. Si dormía, se despierta. |
  | Varios toques seguidos sin parar | Maúlla (con la segunda hoja de sprites). |
  | Doble toque | Salta. Si está sentado se acurruca a dormir; si duerme, se despierta. |

- **Ligero con la batería**: tanto Michi como los juguetes solo piden fotogramas al ritmo de la
  pantalla (`Choreographer`) mientras se mueven; quietos o dormidos únicamente se despiertan cuando
  toca cambiar de fotograma o cumplir un temporizador, los corazones solo crean su ventana no táctil
  mientras flotan, y con la pantalla apagada todo se detiene por completo.

### Sobre el teclado en pantalla

Cuando el sistema informa del área del teclado (`WindowInsets.Type.ime()`) a las ventanas
superpuestas, Michi sube por encima del teclado o se aparta hacia una pared para no tapar lo que
escribes. Sin embargo, por diseño de privacidad en Android (especialmente desde Android 11), el
sistema suele reservar los *insets* del teclado únicamente para la ventana con foco —y Michi usa
`FLAG_NOT_FOCUSABLE` para no robar nunca el foco ni el teclado, sin recurrir a un
`AccessibilityService`—. En los dispositivos donde Android oculta el teclado a los *overlays*, no es
posible detectarlo de forma fiable desde una superposición sin foco; en esos casos puedes apartar a
Michi fácilmente arrastrándolo o tocándolo.

## Juguetes

Cada juguete vive en su propia ventana superpuesta pequeña, ajustada a su tamaño, para que el resto
de la pantalla siga recibiendo toques con normalidad. Todos comparten estilo pixel art con colores
cálidos a juego con Michi.

| Juguete | Cómo funciona |
|---|---|
| **Puntero láser** | Arrastra el punto rojo con el dedo: Michi corre tras él, se agacha y salta a por él (también trepando por las paredes si «Explorar toda la pantalla» está activo). Al soltarlo, se mueve solo unos segundos y se apaga. |
| **Ovillo de lana** | Arrástralo y lánzalo con gravedad, rebotes, giro al rodar y rozamiento. Michi corre hacia él, lo golpea con las patitas y lo empuja. |
| **Caña con pluma** | Mueve la caña con el dedo y la pluma oscilará colgada del hilo. Michi la acecha y salta intentando atraparla con las patas. |
| **Mariposa** | Aparece sola de vez en cuando (puedes desactivarlo en **«Mariposa espontánea»**) o al sacarla tú. Vuela con trayectoria suave; Michi la observa, la acecha y salta a por ella, pero siempre se le escapa por poco. |

**Cómo sacar y guardar juguetes:**
- **Notificación del servicio**: pulsa el botón **Juguetes**.
- **Ajustes rápidos (Quick Settings)**: añade el mosaico **Juguetes de Michi** al panel rápido de
  Android para abrir el selector sin salir de tu app.
- **Pantalla de ajustes**: en la tarjeta **Juguetes**.

**Reglas:**
- Solo puede haber **un juguete activo a la vez**.
- Los juguetes desaparecen solos tras unos **30 s sin usarse** (el láser se apaga tras moverse solo
  al soltarlo, y la mariposa se marcha volando al terminar su recorrido).
- **Cerrar manualmente**: mantén pulsado el juguete para que aparezca una pequeña **X** en su
  esquina superior derecha y tócala para retirarlo.

## Instalar

### Opción 1: descargar el APK ya compilado

Cada `push` compila la app con GitHub Actions (flujo [`Compilar APK`](.github/workflows/android.yml)).

1. Entra en la pestaña **Actions** del repositorio y abre la última ejecución correcta.
2. Descarga el artefacto **Michi-apk** (es un `.zip` con `Michi.apk` y `Michi-debug.apk`).
3. Copia `Michi.apk` a tu móvil o tableta e instálalo (tendrás que permitir «Instalar apps desconocidas»).

> `Michi.apk` es la versión optimizada; está firmada con la clave de depuración para que puedas
> instalarla directamente. Si vas a publicarla, configura tu propia clave en `app/build.gradle.kts`.

### Opción 2: compilar tú mismo

Requisitos: JDK 17 y el SDK de Android (lo más cómodo es Android Studio).

```bash
./gradlew assembleDebug assembleRelease
```

Los APKs quedan en `app/build/outputs/apk/debug/app-debug.apk` y
`app/build/outputs/apk/release/app-release.apk`. Con el dispositivo conectado por USB:

```bash
./gradlew installDebug
```

## Primer uso

1. Abre **Michi**.
2. Pulsa **Conceder permiso** y activa «Mostrar sobre otras apps» (`SYSTEM_ALERT_WINDOW`).
3. Vuelve y pulsa **Soltar a Michi**. En Android 13+ te pedirá permiso para la notificación.
4. Ajusta el **tamaño** (50–200 %), la **velocidad** (50–200 %), **Explorar toda la pantalla** y
   **Mariposa espontánea**; todos los cambios se aplican en vivo.
5. (Opcional) Edita tus **Ajustes rápidos** de Android y añade el mosaico **Juguetes de Michi**.

Para guardar al gato: botón **Guardar a Michi** en la app o en la notificación.

## Cómo está hecho

```
app/src/main/
├── AndroidManifest.xml          Permisos, servicio en primer plano (specialUse),
│                                selector de juguetes y TileService de Ajustes rápidos
├── java/com/catapk/michi/
│   ├── SettingsActivity.kt      Pantalla de ajustes: permiso, soltar/guardar, juguetes y opciones
│   ├── ToyPickerActivity.kt     Selector flotante ligero abierto desde notificación y TileService
│   ├── MichiTileService.kt      Mosaico de Ajustes rápidos (Quick Settings Tile)
│   ├── PetService.kt            Servicio en primer plano: ciclo de vida, notificación, pantalla
│   │                            encendida/apagada, rotación, ajustes y coordinación de juguetes
│   ├── CatController.kt         Cerebro de Michi: 4 superficies, física, gestos, caricias y caza
│   ├── CatSprites.kt            Recorte de las hojas de sprites (principal y opcional) y clips
│   ├── PetView.kt               Vista del gato con volteo y rotación según superficie
│   ├── HeartsOverlay.kt         Ventana temporal no táctil (FLAG_NOT_TOUCHABLE) para corazones
│   ├── ToyManager.kt            Ventana, física, auto-apagado y cierre (X) de cada juguete
│   ├── ToySprites.kt            Sprites pixel art cálidos para juguetes, corazones y cierre
│   ├── ToyType.kt               Tipos de juguete y estado compartido con el gato
│   ├── CatPreviewView.kt        Vista previa animada a escala real en ajustes
│   └── PetPrefs.kt              Preferencias compartidas y altura base según pantalla
└── res/
    ├── drawable-nodpi/
    │   ├── cat_sprite_sheet.png     Hoja principal de sprites (obligatoria)
    │   └── cat_sprite_sheet_2.png   Segunda hoja de sprites (opcional)
    └── raw/keep.xml                 Protege la segunda hoja opcional en builds de release
```

### Ventanas superpuestas

- `TYPE_APPLICATION_OVERLAY` con `FLAG_NOT_FOCUSABLE | FLAG_NOT_TOUCH_MODAL`: las ventanas nunca
  roban el foco ni el teclado, y **los toques fuera del gato o del juguete pasan a la app de debajo**.
- Cada ventana mide **exactamente lo que mide el sprite activo** y se mueve con `updateViewLayout`.
- Los corazones de las caricias se dibujan en su propia ventana aparte con `FLAG_NOT_TOUCHABLE`, que
  se retira automáticamente en cuanto se desvanece el último corazón.
- En Android 11+ se utiliza un *window context* y `WindowMetrics` restando `systemBars()` y
  `displayCutout()`; en Android 8–10 se combinan `rootWindowInsets` (con soporte de *cutout* desde
  Android 9) y métricas reales teniendo en cuenta la barra de navegación lateral en móviles en
  horizontal.

### Hojas de sprites

#### Hoja principal (`res/drawable-nodpi/cat_sprite_sheet.png`)

PNG con fondo transparente en cuadrícula de **4 columnas × 8 filas** (32 sprites mirando a la
derecha):

| Fila | Animación |
|---|---|
| 1 | Quieto y parpadeando |
| 2 | Andando |
| 3 | Corriendo |
| 4 | Sentado (fotograma 2: ojos cerrados; fotograma 3: mirando arriba) |
| 5 | Durmiendo |
| 6 | Saltando (fotograma 1: agachado antes de saltar) |
| 7 | Jugando con las patitas |
| 8 | Estirándose |

#### Segunda hoja opcional (`res/drawable-nodpi/cat_sprite_sheet_2.png`)

Si existe `res/drawable-nodpi/cat_sprite_sheet_2.png` (misma cuadrícula de **4 columnas × 8 filas**,
mirando a la derecha y fondo transparente), `CatSprites` la carga automáticamente, iguala su escala
a la hoja principal y utiliza cada fila en su situación correspondiente:

| Fila | Animación | Cuándo se usa |
|---|---|---|
| 1 | Trepar por la pared | Al trepar o detenerse en las paredes (en lugar de girar la hoja 1) |
| 2 | Colgar del techo | Al andar, colgar o soltarse del techo (fotograma 4 al soltarse) |
| 3 | Acechar agachado | Al acechar y prepararse para atacar a los juguetes |
| 4 | Atacar o lanzarse | Al lanzarse a por el láser, la pluma, el ovillo o la mariposa |
| 5 | Ronronear al acariciarlo | Al acariciar el cuerpo del gato |
| 6 | Bostezar | Al despertar de una siesta y justo antes de dormirse |
| 7 | Asustado | Al aterrizar tras un lanzamiento muy fuerte |
| 8 | Maullar | De vez en cuando por su cuenta o al tocarlo varias veces seguidas |

Si `cat_sprite_sheet_2.png` no está presente, la app compila y funciona exactamente igual usando
giros (90° en paredes, volteo vertical en el techo) y las animaciones de la hoja principal.

**¿Quieres otro gato?** Sustituye `cat_sprite_sheet.png` (y opcionalmente `cat_sprite_sheet_2.png`)
por otras hojas con la misma disposición (4 × 8, fondo transparente, mirando a la derecha). El tamaño
de cada imagen puede ser distinto: `CatSprites` recorta cada fila automáticamente y ajusta la escala.

## Requisitos

- Android 8.0 (API 26) o superior, tanto en **móviles** como en **tabletas**.
- Permisos: `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` y
  `POST_NOTIFICATIONS` (Android 13+).
