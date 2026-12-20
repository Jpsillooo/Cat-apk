# Michi 🐾 — un gatito que vive en tu móvil o tableta

**Michi** es una mascota virtual para Android (Kotlin) pensada tanto para **teléfonos** como para
**tabletas**: un gato atigrado en pixel art que pasea por toda la pantalla en 2D, corre, salta,
ronronea con tus caricias, persigue sus juguetes y se acurruca a dormir **por encima de cualquier
app**, sin molestarte mientras usas el dispositivo.

![Animaciones de Michi](docs/animaciones.gif)

## Qué hace

- **Dos modos de movimiento** (en *Preferencias › Zona de paseo*):
  - **Toda la pantalla** *(por defecto)*: la pantalla entera es su suelo visto desde arriba. Recorre
    libremente cualquier punto `(x, y)` de la zona visible usando los sprites laterales cuando va en
    horizontal (dentro de ~35°) y los **sprites de vista cenital** cuando sube, baja o se mueve en
    diagonal (con histéresis para evitar parpadeos y manteniendo su orientación al detenerse). Si lo
    sueltas, aterriza suavemente en el sitio con un ligero rebote; si lo lanzas, se desliza con
    rozamiento rebotando en los bordes. Prefiere dormir cerca de bordes y esquinas para estorbar lo
    menos posible.
  - **Solo la parte de abajo**: el comportamiento clásico, limitado al borde inferior con gravedad
    hacia abajo.
- **Adaptado a móvil y tableta**: el tamaño por defecto se ajusta al ancho más pequeño de la pantalla
  (más contenido en teléfonos, 110 dp base en tabletas), la rotación conserva la posición relativa
  `(x, y)` siempre dentro de la pantalla, y respeta barras del sistema, barra de tareas de tabletas,
  barra de navegación lateral en móviles en horizontal y recortes de cámara.
- **Tiene energía**: se cansa al moverse y la recupera durmiendo. Por la noche (de 23:00 a 7:00)
  está más dormilón. Si apagas la pantalla un rato, al volver te lo encontrarás echando la siesta.
- **Reacciona a tus gestos** (solo sobre el gato; el resto de la pantalla funciona como siempre):

  | Gesto | Reacción |
  |---|---|
  | Deslizar despacio sobre el gato | **Acariciar**: se sienta, cierra los ojos (o ronronea con la segunda hoja) y suben pequeños corazones. Si sigues acariciando unos segundos, se tumba a dormir. |
  | Acariciar la cabeza (tercio delantero) | Levanta la mirada contento mientras le salen corazones. |
  | Mantener pulsado (~0,4 s) o deslizar rápido | **Coger en brazos**: lo llevas por la pantalla y puedes lanzarlo. En «Toda la pantalla» se desliza con rozamiento y rebota en los bordes; en «Solo la parte de abajo» cae con gravedad. Un lanzamiento muy fuerte lo asusta si existe la hoja extra. |
  | Toque | Se pone contento y juega con las patitas, o se estira. Si dormía, se despierta. |
  | Varios toques seguidos sin parar | Maúlla (con la segunda hoja de sprites). |
  | Doble toque | Salta. Si está sentado se acurruca a dormir; si duerme, se despierta. |

- **Ligero con la batería**: tanto Michi como los juguetes solo piden fotogramas al ritmo de la
  pantalla (`Choreographer`) mientras se mueven; quietos o dormidos únicamente se despiertan cuando
  toca cambiar de fotograma o vencer un temporizador, los corazones solo existen mientras flotan en
  su ventana no táctil (`FLAG_NOT_TOUCHABLE`), y con la pantalla apagada todo se detiene del todo.

### Sobre el teclado en pantalla

Cuando el sistema informa del área del teclado (`WindowInsets.Type.ime()`) a las ventanas
superpuestas, Michi se aparta hacia arriba para no tapar lo que escribes. Por privacidad en Android
(especialmente desde Android 11), el sistema suele reservar los *insets* del teclado para la ventana
con foco y Michi usa `FLAG_NOT_FOCUSABLE` para no robar nunca el foco ni requerir un
`AccessibilityService`; en los dispositivos donde Android oculta el teclado a los *overlays*, puedes
apartar a Michi fácilmente arrastrándolo o tocándolo.

## Juguetes

Cada juguete vive en su propia ventana superpuesta pequeña, ajustada a su tamaño, para que el resto
de la pantalla siga recibiendo toques con normalidad. Todos comparten estilo pixel art con colores
cálidos a juego con Michi y funcionan en 2D en «Toda la pantalla».

| Juguete | Cómo funciona |
|---|---|
| **Puntero láser** | Arrastra el punto rojo con el dedo: Michi corre tras él en cualquier dirección, se agacha y se lanza a por él. Al soltarlo, se mueve solo unos segundos y se apaga. |
| **Ovillo de lana** | En «Toda la pantalla» rueda libremente en 2D con rozamiento y rebota en los 4 bordes; en «Solo la parte de abajo» cae con gravedad. Michi corre hacia él, lo golpea con las patitas y lo empuja. |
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

## Instalar y actualizar

### Opción 1: descargar el APK de GitHub Actions

Cada `push` ejecuta los tests unitarios y compila los APK con GitHub Actions (flujo
[`Compilar APK`](.github/workflows/android.yml)).

1. Entra en la pestaña **Actions** del repositorio y abre la última ejecución correcta.
2. Descarga el artefacto **Michi-apk** (contiene `Michi.apk` y `Michi-debug.apk`).
3. Copia `Michi.apk` a tu móvil o tableta e instálalo (permite «Instalar apps desconocidas» si es la
   primera vez).

### Cómo actualizar la app instalando el APK nuevo encima

Para poder actualizar Michi directamente encima de la versión instalada (conservando tus ajustes y
permisos, sin desinstalar), los APK de release deben firmarse siempre con la **misma clave fija** y
tener un `versionCode` superior (en GitHub Actions `versionCode` sube automáticamente con
`GITHUB_RUN_NUMBER`; en compilaciones locales vale `1`).

1. **Configura una única vez la firma fija en el repositorio** (ver apartado siguiente).
2. Si tenías instalada una versión antigua firmada con clave de depuración, desinstálala **una sola
   vez** antes de instalar el primer `Michi.apk` firmado con tu clave fija.
3. A partir de entonces, para actualizar: descarga el nuevo `Michi.apk` desde Actions, ábrelo en tu
   móvil o tableta y pulsa **Actualizar**. Android sustituirá la app manteniendo tu configuración.

### Configurar la firma fija en GitHub Actions (una sola vez)

Nunca subas el archivo `.jks` ni sus contraseñas al repositorio (`.gitignore` ya ignora `*.jks` y
`*.keystore`).

1. Crea el *keystore* en tu equipo con `keytool` (incluido en el JDK 17):
   ```bash
   keytool -genkeypair -v -keystore michi-release.jks -alias michi \
     -keyalg RSA -keysize 2048 -validity 10000
   ```
2. Convierte el *keystore* a Base64 (en una sola línea):
   - **Windows (PowerShell)**:
     ```powershell
     [Convert]::ToBase64String([IO.File]::ReadAllBytes("michi-release.jks")) | Set-Clipboard
     ```
   - **Linux / macOS**:
     ```bash
     base64 -w 0 michi-release.jks
     ```
3. En GitHub, entra en **Settings › Secrets and variables › Actions › New repository secret** y añade
   estos cuatro secretos:
   - `MICHI_KEYSTORE_BASE64`: la cadena Base64 copiada en el paso 2.
   - `MICHI_KEYSTORE_PASSWORD`: la contraseña del almacén (*keystore*).
   - `MICHI_KEY_ALIAS`: el alias elegido (p. ej. `michi`).
   - `MICHI_KEY_PASSWORD`: la contraseña de la clave (normalmente la misma).

Si los secretos no están configurados o compilas en local sin esas variables de entorno, Gradle usa
automáticamente la firma de depuración para que la compilación nunca falle.

### Opción 2: compilar tú mismo

Requisitos: JDK 17 y el SDK de Android (API 35).

```bash
./gradlew testDebugUnitTest assembleDebug assembleRelease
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
4. Elige la **zona de paseo** (*Toda la pantalla* o *Solo la parte de abajo*), ajusta el **tamaño**
   (50–200 %), la **velocidad** (50–200 %) y **Mariposa espontánea**; los cambios se aplican en vivo.
5. (Opcional) Edita tus **Ajustes rápidos** de Android y añade el mosaico **Juguetes de Michi**.

Para guardar al gato: botón **Guardar a Michi** en la app o en la notificación.

## Cómo está hecho

```
app/src/
├── main/
│   ├── AndroidManifest.xml          Permisos, servicio en primer plano (specialUse),
│   │                                selector de juguetes y TileService de Ajustes rápidos
│   ├── java/com/catapk/michi/
│   │   ├── CatModel.kt              Modelos puros Kotlin: Anim, Clip, Clips, MotionMode, WorldBounds
│   │   ├── CatOrientation.kt        Vista lateral/cenital con histéresis (~35°) y caja girada
│   │   ├── CatBrain.kt              Máquina de estados pura, movimiento 2D/inferior, juguetes y vigilante
│   │   ├── CatController.kt         Ventana superpuesta, gestos, límites de pantalla y bucle Choreographer
│   │   ├── CatSprites.kt            Recorte y escalado automático de las 3 hojas de sprites
│   │   ├── PetView.kt               Vista del gato con volteo, giro diagonal y rebote de aterrizaje
│   │   ├── HeartsOverlay.kt         Ventana temporal no táctil (FLAG_NOT_TOUCHABLE) para corazones
│   │   ├── ToyManager.kt            Ventana, física 2D/gravedad, auto-apagado y cierre (X) de juguetes
│   │   ├── ToySprites.kt            Sprites pixel art cálidos para juguetes, corazones y cierre
│   │   ├── ToyType.kt               Tipos de juguete y estado compartido con el gato
│   │   ├── PetService.kt            Servicio en primer plano: ciclo de vida, notificación y pantalla
│   │   ├── MichiTileService.kt      Mosaico de Ajustes rápidos (Quick Settings Tile)
│   │   ├── ToyPickerActivity.kt     Selector flotante ligero de juguetes
│   │   ├── SettingsActivity.kt      Pantalla de ajustes
│   │   ├── CatPreviewView.kt        Vista previa animada a escala real en ajustes
│   │   └── PetPrefs.kt              Preferencias compartidas y altura base según pantalla
│   └── res/
│       ├── drawable-nodpi/
│       │   ├── cat_sprite_sheet.png      Hoja lateral principal (obligatoria)
│       │   ├── cat_sprite_sheet_2.png    Hoja lateral extra (opcional)
│       │   └── cat_sprite_sheet_top.png  Hoja cenital (opcional)
│       └── raw/keep.xml                  Protege las hojas opcionales en builds de release
└── test/java/com/catapk/michi/
    ├── CatBrainTest.kt              Tests JUnit de estados, juguetes y vigilante anti-bloqueo
    └── CatOrientationTest.kt        Tests JUnit de histéresis lateral/cenital, giros y caja girada
```

### Hojas de sprites

Todas las hojas son PNG con **fondo transparente** en cuadrícula de **4 columnas × 8 filas**. El
tamaño de cada imagen puede variar: `CatSprites` recorta cada fila automáticamente y ajusta la
escala respecto a la hoja principal.

#### 1. Hoja lateral principal (`res/drawable-nodpi/cat_sprite_sheet.png`)

Obligatoria. Sprites mirando a la derecha:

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

#### 2. Hoja cenital opcional (`res/drawable-nodpi/cat_sprite_sheet_top.png`)

Opcional. El gato visto desde arriba (lomo y cabeza) con la **cabeza apuntando hacia ARRIBA**. Se
usa en el modo **Toda la pantalla** al moverse en vertical o diagonal marcada (> ~35° sobre la
horizontal): al bajar recto se voltea verticalmente y en diagonales se gira al ángulo de dirección.
Si no existe, la app compila y funciona igualmente usando las animaciones laterales sin rotarlas.

| Fila | Animación (vista cenital) |
|---|---|
| 1 | Andar |
| 2 | Correr |
| 3 | Quieto (moviendo la cola) |
| 4 | Sentado |
| 5 | Durmiendo hecho una bola |
| 6 | Abalanzarse o saltar |
| 7 | Jugar con las patas |
| 8 | Estirarse |

#### 3. Hoja lateral extra opcional (`res/drawable-nodpi/cat_sprite_sheet_2.png`)

Opcional. Sprites mirando a la derecha:

| Fila | Animación | Cuándo se usa |
|---|---|---|
| 1 | Trepar por la pared | Reservada (formato 4 × 8) |
| 2 | Colgar del techo | Reservada (formato 4 × 8) |
| 3 | Acechar agachado | Al acechar y prepararse para atacar a los juguetes |
| 4 | Atacar o lanzarse | Al lanzarse a por el láser, la pluma, el ovillo o la mariposa |
| 5 | Ronronear al acariciarlo | Al acariciar el cuerpo del gato |
| 6 | Bostezar | Al despertar de una siesta y justo antes de dormirse |
| 7 | Asustado | Al terminar un lanzamiento muy fuerte |
| 8 | Maullar | De vez en cuando por su cuenta o al tocarlo varias veces seguidas |

## Requisitos

- Android 8.0 (API 26) o superior, tanto en **móviles** como en **tabletas**.
- Permisos: `SYSTEM_ALERT_WINDOW`, `FOREGROUND_SERVICE`, `FOREGROUND_SERVICE_SPECIAL_USE` y
  `POST_NOTIFICATIONS` (Android 13+).
