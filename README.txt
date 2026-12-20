GraveViewer - addon para AxGraves 1.34.0 (Paper 1.21.4, Java 21)

COMPILAR
  Necesitas JDK 21 y Maven.
  En esta carpeta:   mvn clean package
  Resultado:         target/GraveViewer-1.0.0.jar
  Copialo a /plugins (junto a AxGraves) y reinicia el servidor.

COMANDO
  /tumbasradio <radio> <tiempo>      (alias: /gradio, /tumbas)
  Ej: /tumbasradio 30 2h  -> tumbas a 30 bloques en las ultimas 2 horas
  Tiempo: s, m, h, d combinables (1h30m). Sin letra = minutos.

PERMISOS
  graveviewer.use       abrir el menu
  graveviewer.teleport  clic derecho en una tumba = teletransporte
