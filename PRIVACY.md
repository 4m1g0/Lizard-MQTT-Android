# Privacy policy of Lizard MQTT for Android

*In force since 30 December 2026. [Versión en español](#política-de-privacidad-de-lizard-mqtt-para-android)*

Lizard MQTT is a tool to debug MQTT. It has no accounts, no advertising, no analytics and no crash reports. Its developer (4m1g0) receives no data from the application.

## What leaves the phone

The application connects only to the MQTT brokers that you write in it. It sends them what MQTT needs (client identifier, and the user name, password or
client certificate if you set them), your subscriptions and the messages that you publish. As in any connection, the broker sees your IP address. What each broker does with
these data depends on who runs it, not on this application.

With TLS the connection is encrypted. If the phone does not know the certificate of the broker, the application shows its fingerprint and sends nothing until you accept it.
You can also choose connections without TLS: then others on the network may be able to read the traffic, passwords included.

When you share or export something, it goes to the application or the folder that you choose.

## What is kept on the phone

- Your connections, decoding rules, schemas and options, in the private storage of the application.
- Passwords and private keys, encrypted with a key of the Android Keystore.
- The latest messages that you published, to send them again. They are not encrypted by the application.
- The messages received are only in memory, and disappear when the application closes, unless you save or export them.

The application does not take part in the backups of Android. Deleting a connection deletes its password and its key; uninstalling the application, or deleting its data in the
settings of Android, deletes everything except the files that you exported.

## Permissions

- Network: to connect to your brokers.
- Notifications, foreground service and keeping the phone awake: to keep the connections that you opened receiving with the screen off, with a notification that lets
  you stop them.

The application does not ask for location, contacts, camera, microphone or access to all your files: it only reads the files that you choose.

## Children, changes and contact

The application is a technical tool, not directed at children. Changes to this policy appear on this page, and its history is public in the repository. Questions:
[open an issue](https://github.com/4m1g0/Lizard-MQTT-Android/issues), or write to the address shown in the page of the application in Google Play.

---

# Política de privacidad de Lizard MQTT para Android

*En vigor desde el 30 de diciembre de 2026.*

Lizard MQTT es una herramienta para depurar MQTT. No tiene cuentas, publicidad, analítica ni informes de errores. Su desarrollador (4m1g0) no recibe ningún dato de la
aplicación.

## Qué sale del móvil

La aplicación solo se conecta a los brokers MQTT que escribas en ella. Les envía lo que MQTT necesita (el identificador de cliente y, si los pones, el usuario, la contraseña
o el certificado de cliente), tus suscripciones y los mensajes que publiques. Como en cualquier conexión, el broker ve tu dirección IP. Lo que cada broker haga con esos datos
depende de quien lo gestione, no de esta aplicación.

Con TLS la conexión va cifrada. Si el móvil no reconoce el certificado del broker, la aplicación enseña su huella y no envía nada hasta que lo aceptes. También puedes elegir
conexiones sin TLS: en ese caso, otras personas en la red podrían leer el tráfico, incluidas las contraseñas.

Cuando compartes o exportas algo, va a la aplicación o la carpeta que elijas.

## Qué se guarda en el móvil

- Tus conexiones, reglas, esquemas y opciones, en el almacenamiento privado de la aplicación.
- Las contraseñas y claves privadas, cifradas con una clave del almacén de claves de Android.
- Los últimos mensajes que has publicado, para poder repetirlos. La aplicación no los cifra.
- Los mensajes recibidos solo están en memoria y desaparecen al cerrar la aplicación, salvo que los guardes o los exportes.

La aplicación no participa en las copias de seguridad de Android. Al borrar una conexión se borran su contraseña y su clave; al desinstalar la aplicación, o borrar sus datos en
los ajustes de Android, se borra todo menos los archivos que hayas exportado.

## Permisos

- Red: para conectarse a tus brokers.
- Notificaciones, servicio en primer plano y mantener el móvil despierto: para que las conexiones que has abierto sigan recibiendo con la pantalla apagada, con una
  notificación desde la que puedes pararlas.

La aplicación no pide la ubicación, los contactos, la cámara, el micrófono ni el acceso a todos tus archivos: solo lee los archivos que elijas.

## Menores, cambios y contacto

La aplicación es una herramienta técnica y no está dirigida a menores. Los cambios de esta política aparecen en esta página, y su historial es público en el repositorio. Dudas:
[abre una incidencia](https://github.com/4m1g0/Lizard-MQTT-Android/issues) o escribe a la dirección que aparece en la ficha de la aplicación en Google Play.
