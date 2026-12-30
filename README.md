# Mando Tele

App para Google TV que abre una web en tu red de casa para manejar la tele y las luces de Alexa desde el móvil.

**Descargar:** https://github.com/gomantv-ui/mando-tele/releases/latest/download/mando-tele.apk

1. Instala la app en la tele y ábrela.
2. Escanea el código QR con el móvil, conectado a la misma wifi.
3. Pulsa «Mostrar código en la tele» y escribe el código que salga. Solo la primera vez.

Las luces y enchufes funcionan con rutinas de Alexa a través de [Voice Monkey](https://voicemonkey.io). El token se guarda en la tele, nunca en este repositorio.
La web solo atiende a la red local y pide un PIN. No abras el puerto 8090 en el router.

El protocolo del mando sigue la documentación del proyecto [androidtvremote2](https://github.com/tronikos/androidtvremote2) (Apache 2.0).
