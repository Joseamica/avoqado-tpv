# App de campo (`:campo`, com.jaac.avoqado_tpv.campo) — cambios por versión

Esta app tiene su propia versión y su propio release firmado (`.github/workflows/campo-release.yml`), aparte de la app de
las terminales: por eso sus cambios van aquí y no en el `CHANGELOG.md` de la raíz, que es el de las notas de versión de la
TPV (`/avoqado:release-production`).

## 0.7.0 (código 8) — registro de comida
- **Registro de comida, si la sucursal lo tiene prendido**: en el Inicio, con el turno abierto, sale «Iniciar comida». Mientras come se ve «EN COMIDA» con
  su reloj y no se puede vender; termina con «Terminar comida» o sola a los 45 minutos, aunque la app esté cerrada. Es una por turno, guarda la hora y la
  ubicación del toque (sin foto) y funciona sin señal. Si marca su salida en plena comida, la comida acaba a esa hora.
- La configuración de la sucursal también se refresca al abrir la app, si la guardada tiene más de una hora.

## 0.6.1 (código 7) — lo guardado sin señal
- **Si la versión nueva no cabe, «Actualizar» lo dice (hz:ae1ef5f1:D2)**: con el celular lleno salía «No se pudo bajar la versión nueva. Intenta
  otra vez con señal.» (o el texto de Android en inglés al instalar). Ahora dice «El celular no tiene espacio: libera un poco y vuelve a
  intentar.», y con espacio libre el mismo botón funciona. «Actualizar datos», en Ayuda, también lo dice.
- **Lo guardado sin señal queda en el disco (hz:f04f51bf:D4)**: una venta, una checada o una evidencia recién guardada podía faltar si el
  celular se apagaba de golpe segundos después (se acabó la pila, se trabó y lo apagaron a la fuerza). Desde Android 9 la base confirmaba
  antes de mandar al disco; ahora lo manda antes de contestar, y la foto se manda al disco antes que su registro, para que no quede una
  venta con su foto vacía (esa foto nunca terminaba de subir y detenía lo que venía detrás). Cerrar la app nunca perdió nada.
- **Una foto que ya se dañó no detiene lo demás (hz:f04f51bf:D4)**: si un apagado de golpe la dejó vacía con la 0.6.0 o anterior, sale «La foto se
  dañó en el celular» con «Corregir», para tomarla otra vez, y lo que venía detrás sube.
- **«Mis SIMs» queda en el disco (hz:f04f51bf:D7)**: tras un apagado de golpe la lista podía quedar vacía en celulares con disco f2fs, y sin señal no
  dejaba vender hasta bajarla otra vez. Ahora la lista nueva se manda al disco antes de tomar el lugar de la anterior. Aceptar un lote la escribe una
  vez, no una por SIM, y nunca en el hilo de la pantalla.
- **Con el celular lleno, la app lo dice y no se cierra (hz:f04f51bf:D8)**: en «Ventas pendientes por subir», «Corregir» o «Quitar de mi celular» sin
  espacio cerraba la app; ahora sale «No se guardó. El celular no tiene espacio: libera un poco y vuelve a intentar.», lo mismo que al vender (ahí también
  se cerraba), checar y en «Mis SIMs» (salía en inglés). Y si lo que no cupo es la foto, ya no dice que la foto no está. Con señal pasaba más: la app se
  cerraba sola cada pocos minutos, y al abrir «Mis SIMs» o buscar una SIM que no está en la lista; ahora sigue abierta y dice que la lista nueva no cupo. Sólo se
  sigue cerrando, a propósito, si lo que no cabe es quién entró (la activación, el PIN o la sesión que se renueva).

## 0.6.0 (código 6) — lo que pidió el cliente en sus pruebas del 26-nov (Asana 1220750328814319)
- «Mis ventas» por mes: dentro de «Por revisar», «Exitosas» y «Rechazadas», las ventas van por mes, del más reciente al más
  viejo («noviembre 2026 (45)»), en la zona del celular. Va abierto el mes actual (o el más reciente) y los demás cerrados: un
  toque los abre. Una SIM que viene del SERVIDOR va con la hora real de la venta (`saleAt`) o, si falta, `soldAt`; la venta del
  celular que la lista todavía no trae, con la hora local de esa venta (corregir el precio no la cambia). Lo que no trae fecha va al final, en «Sin fecha».
  «Por subir» no cambia. La copia guardada por la 0.5.0 se sigue leyendo sin red: al actualizar no se pierden «Mis ventas» ni
  las SIMs del escáner.
- Foto de la galería: junto a «📷 Tomar la foto» está «Elegir de la galería» (selector del sistema, sin permisos) en Vender
  (vinculación y portabilidad), en «Corregir evidencia» de «Mis ventas» y en «Ventas pendientes por subir». La imagen se copia
  al celular antes de nada y pasa por la misma compresión que la de la cámara, también sin red; si no se puede leer, lo dice.
  Mientras se copia (~1 s) la pantalla queda bloqueada con «Guardando la foto…»: no se toca nada y «atrás» no sale. Si sale
  bien, reemplaza la foto de ese espacio; si falla, se queda la anterior y se dice qué pasó.
- No se vende sin entrada: sin turno abierto en el celular (también uno checado sin red), el mosaico «Vender SIM» dice «Checa tu
  entrada para vender» y lleva a «Checar entrada». Lo mismo con una entrada sin red que el SERVIDOR rechazó, también tras
  reabrir la app (el Inicio dice «Tu entrada no se aceptó: <motivo>» y Checar y Vender llevan a «Ventas pendientes por subir»,
  donde está «Quitar de mi celular»), y con la entrada de otra sucursal. Con la entrada de una sucursal y la sesión en otra, «Checar» ofrece la
  entrada de ésta (nunca la salida de la otra); esa entrada se guarda normal y, si el SERVIDOR ya tenía una, se usa con
  «Usar esa entrada». El celular guarda un solo turno: el de la otra sucursal se reemplaza en el celular sin mandarle salida.
  Límite conocido: si la persona tiene entradas abiertas en dos sucursales y el SERVIDOR contesta «ya tienes entrada» con la de
  la OTRA, la app lo dice («Tu entrada abierta es de …») y no adopta nada; lo resuelve la salida olvidada esa noche. Al usar la entrada que ya tenía el SERVIDOR («Usar esa entrada»), la hora
  del turno es la de esa entrada, no la del intento rechazado. «Registrar venta» lo revisa en la misma escritura de la venta y con la misma hora que la fecha: si el turno
  venció con la pantalla abierta, no se guarda. Subir fotos pendientes y corregir evidencia no piden entrada.
- La hora de corte de la salida olvidada viene de la sucursal (`asistencia` de `GET tpv/modules`), en la zona de la sucursal
  (`timezone`; sin ella, la del celular): con «22:00», el turno vence en el siguiente 22:00 que caiga al menos 1 h después de
  la entrada, armado por fecha como en el SERVIDOR (el cambio de horario no lo mueve). Sin hora, como antes: 04:00, nunca antes
  de 12 h. En los dos casos el celular da su margen de 3 h (con corte a las 22:00, se vende hasta la 01:00): decisión del
  founder del 26-nov («B»), la app sólo exige una entrada válida (de esa sucursal, no rechazada y vigente) y la hora exacta la
  aplica el SERVIDOR con la salida olvidada. Con la salida olvidada apagada, no vence. Se guarda con la configuración de la
  sucursal: sin red se usa la última que bajó (también con señal, hasta que la copia se actualiza). El aviso de la entrada
  que se quedó sin salida termina en «Marca una entrada nueva» (con un corte del mismo día, las dos son de hoy).
- Límite conocido (igual que la cámara desde la 0.5.0): la foto de una venta o corrección que todavía no se registra vive en
  la pantalla; si Android cierra la app antes de «Registrar venta» o «Enviar», hay que tomarla o elegirla otra vez.
- GPS del turno: si la persona no marcó salida y el turno ya es de un día terminado («salida olvidada»), el celular deja de
  guardar y mandar su ubicación: ninguna lectura de después del límite se guarda (tampoco la que lo cruza mientras busca la
  señal). El servicio se para en su siguiente lectura (cada 30 min con el celular despierto) o al abrir la app, y se quita
  el aviso fijo «Turno activo»; si Android revive el servicio solo, se para de inmediato. Antes el GPS seguía a nombre de un
  turno que el servidor ya había cerrado (hz:nube0000:na1c5a48).
- Límite conocido: en los segundos en que una venta hecha sin red está subiendo, si «Mis ventas» se actualiza justo entre que
  la SIM queda vendida y se crea su verificación, esa venta puede salir en el mes de subida hasta la siguiente actualización.
- Mientras se copia una foto de la galería tampoco se puede buscar otra SIM, y si la copia falla el aviso sale junto a esa foto.
- Una salida que llega después de la hora de corte de la tienda (el SERVIDOR la anota sin usarla) ya no se ve como «hecha»: sale
  en «Ventas pendientes por subir» el aviso «Tu salida llegó después de la hora de corte de tu tienda: quedó anotada y la revisa tu
  gerente.».

## 0.5.0 (código 5) — lo que pidió PlayTelecom en sus pruebas (Asana 1220750328814319, 20-nov)
- Venta sin costo: si la SIM no trae precio fijo, el importe puede ser $0 (como «Regalar (Gratis)» en la terminal); la
  confirmación dice «Sin costo».
- «Mis ventas», aparte de «Mis SIMs»: Por revisar (con «Corregir evidencia»), Exitosas y Rechazadas. Una venta rechazada ya
  no sale como «Vendida». El Inicio dice cuántas hay por revisar.
- «Mis pendientes» ahora se llama «Ventas pendientes por subir», y una venta sin señal sale en una sola línea: su foto y su
  número viajan con ella.
- Sin señal, «Mis ventas», «Mis SIMs», «N en tu custodia» y el escáner ya no se equivocan cuando la lista del celular va
  atrasada: cada SIM se decide con lo último que hizo el celular y cómo terminó. Una venta quitada o descartada no sale en
  «Exitosas», una que ya subió no vuelve a «En tu custodia» ni se deja escanear otra vez, una SIM ya aceptada no regresa a
  «Por aceptar» al quitar su venta, y la venta de una SIM que te reasignaron sigue en «Mis ventas».

## 0.4.0 (código 4) — la primera que se reparte
- Pantallas rehechas sobre los mockups aprobados el 8-nov: Inicio en mosaicos (Vender SIM, Mis SIMs con «N en tu custodia»,
  Checar con «Entraste HH:MM», Mis pendientes con contador) y chip de turno; Activar con el código en 6 cuadros; PIN con
  iniciales y teclado; Vender con zona de escáner, tarjeta de la SIM y «Registrar venta» fijo; venta guardada con palomita;
  Checar con una sola acción y la selfie con óvalo; Mis SIMs, Mis pendientes y Ayuda con el mismo estilo. Tema claro
  completo con los colores de la TPV (sin el lila por defecto de Material3) y ancho máximo en pantallas anchas.
- Lo que se lee, se lee: textos de aviso y verdes con contraste de 4.5:1 o más (lo cuida una prueba), avisos con fondo sólido
  aunque vayan encima de la cámara, y la banda «Sin señal» también en el escáner y las fotos, sin reiniciar la cámara al ir y
  venir la señal. Checar ya no afirma «Ubicación activada» con sólo el permiso; «N en tu custodia» cuenta sólo la sucursal en
  la que entraste, y «Entraste HH:MM» sólo sale si la entrada se marcó en este celular.
- Detalles de pantalla del full-testing del bloque 2 (D2): «Actualizar» en Mis SIMs dice «No se pudo actualizar, revisa tu
  señal.»; la banda «Sin señal» sale una sola vez; el GPS se revisa al volver al frente y Checar dice su estado actual;
  «Subiendo N» cuenta sólo lo que de verdad sube.

## 0.3.0 (código 3) — bloque 3, distribución (no se repartió)
- Se actualiza sola por su carril `ANDROID_CAMPO`: revisa, baja, comprueba (SHA-256, paquete, versión y firma) e instala con
  la confirmación de Android; una versión obligatoria frena lo nuevo y deja subir la cola y marcar salida.
- Release firmado con la llave propia de la app de campo (huella `d9d5375f…1079`).

## 0.2.0 (código 2) — bloque 2, la app del celular (no se repartió)
- Entrada con código y PIN, venta de SIM, custodia, evidencia, checada con GPS en primer plano, «Mis pendientes» y ayuda,
  todo con la cola sin red (lo hecho se guarda antes de tocar la red y sube solo).
