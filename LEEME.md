# Hub Bebé · app para la tablet

App de Android que convierte la tablet en el centro del cuarto de Julián:

- Abre la app web del diario (hub-bebe.vercel.app) en pantalla completa y modo tablet.
- Queda como **pantalla de inicio**: al prender la tablet o tocar Inicio, vuelve siempre a la app.
- Mantiene la pantalla encendida, baja el brillo de noche y la atenúa tras unos minutos sin uso. El primer toque solo la despierta.
- Cuida la batería y la temperatura: si la tablet se calienta, baja el brillo sola y avisa al celular.
- Si se cierra por un error, vuelve a abrirse sola.
- Deja preparado el camino para Home Assistant: API local, webhook y comandos.

Cada vez que se sube un cambio a este repositorio, GitHub arma la APK sola. Se descarga desde **Releases**.

## 1. Instalar

1. En la tablet, entrá a este repositorio desde el navegador, con tu usuario de GitHub, y en **Releases** bajá `hub-bebe-tablet.apk`.
2. Abrila. Si Android lo pide, permití "Instalar apps de esta fuente".
3. Tocá **Inicio**. Cuando pregunte qué app usar como pantalla de inicio, elegí **Hub Bebé → Siempre**.
4. Iniciá sesión en la app con tu usuario del diario. Queda guardado.

Las versiones nuevas se instalan encima de la anterior sin perder nada.

## 2. Ajustes de la Samsung para estar siempre enchufada

- **Ajustes → Batería → Protección de batería → Máxima (80 %)** (o "Proteger batería 85 %"). Es lo más importante: la batería nunca queda al 100 %.
- **Ajustes → Batería → Límites de uso en segundo plano:** agregá Hub Bebé a "Apps que nunca entran en reposo".
- **Ajustes → Pantalla → Tiempo de espera de la pantalla:** el máximo. La app igual mantiene la pantalla encendida.
- Usá el cargador original y dejá la tablet en un lugar ventilado, no sobre una superficie blanda y lejos del sol.

## 3. Menú oculto

Tocá **5 veces seguidas la esquina superior izquierda** de la pantalla. El PIN inicial es **1234**; cambialo desde el mismo menú. Opciones:

- **Recargar la página.**
- **Ajustes:** brillo de día y de noche, horario de la noche, minutos sin tocar antes de atenuar, temperatura de aviso y temperatura crítica, porcentajes de carga, webhook de Home Assistant y PIN.
- **Estado y API:** batería, temperatura, dirección y clave de la API local.
- **Salir del modo kiosco**, para entrar a los Ajustes de Android.

## 4. Modo kiosco total (opcional)

Sin esto, la app ya es la pantalla de inicio, pero alguien podría deslizar desde abajo y abrir otra app. Para bloquearla del todo hay que hacerla "dueña del dispositivo". Se hace una sola vez, desde una computadora:

1. En la tablet, quitá temporalmente las cuentas (Google y Samsung) en **Ajustes → Cuentas**. Android no deja hacer este paso si hay cuentas.
2. Activá **Opciones de desarrollador** (tocá 7 veces "Número de compilación") y adentro **Depuración USB**.
3. Conectá la tablet por USB a la computadora y ejecutá:
   ```
   adb shell dpm set-device-owner ar.hubbebe.tablet/.Admin
   ```
4. Volvé a agregar las cuentas.

Para deshacerlo: menú oculto → Salir del modo kiosco → Ajustes de Android → Apps → Hub Bebé → desinstalar. Desde el menú oculto también se puede volver a activar el kiosco.

## 5. Home Assistant

### API local (puerto 2323, solo dentro de la red de la casa)

Toda petición lleva la clave que muestra el menú oculto, como `?clave=…` o con el encabezado `X-Clave`.

| Ruta | Qué hace |
|---|---|
| `/estado` | Batería, si está cargando, temperatura, salud, brillo, IP y modelo, en JSON |
| `/brillo?valor=30&minutos=10` | Fija el brillo por un rato |
| `/despertar` | Sube el brillo como si alguien la tocara |
| `/hablar?texto=Hola` | La tablet dice el texto en voz alta |
| `/recargar` | Recarga la página |
| `/comando?accion=pis` | Le pasa una acción a la app: `pis`, `pisc`, `toma`, `sueno` |

Ejemplo en `configuration.yaml`:

```yaml
rest:
  - resource: http://IP-DE-LA-TABLET:2323/estado
    headers:
      X-Clave: TU-CLAVE
    scan_interval: 120
    sensor:
      - name: Tablet bebé batería
        value_template: "{{ value_json.bateria }}"
        unit_of_measurement: "%"
      - name: Tablet bebé temperatura
        value_template: "{{ value_json.temperatura }}"
        unit_of_measurement: "°C"

rest_command:
  tablet_hablar:
    url: "http://IP-DE-LA-TABLET:2323/hablar?texto={{ texto | urlencode }}"
    headers:
      X-Clave: TU-CLAVE
```

### Webhook: la tablet le avisa a Home Assistant

En el menú oculto → Ajustes, poné `http://IP-DE-HOME-ASSISTANT:8123/api/webhook/tablet_bebe`. La tablet manda un POST con su estado y un `evento`:

- `carga_completa`: llegó al porcentaje máximo estando enchufada. Sirve para apagar el enchufe inteligente.
- `carga_baja`: bajó al mínimo estando desenchufada. Sirve para prender el enchufe.
- `temperatura_alta`, `temperatura_normal`, `temperatura_critica`.

Automatización de ejemplo para el enchufe del cargador:

```yaml
automation:
  - alias: Cargador de la tablet
    trigger:
      - platform: webhook
        webhook_id: tablet_bebe
        local_only: true
    action:
      - choose:
          - conditions: "{{ trigger.json.evento in ['carga_completa', 'temperatura_alta', 'temperatura_critica'] }}"
            sequence:
              - service: switch.turn_off
                target: { entity_id: switch.enchufe_tablet }
          - conditions: "{{ trigger.json.evento == 'carga_baja' }}"
            sequence:
              - service: switch.turn_on
                target: { entity_id: switch.enchufe_tablet }
```

Si la Samsung ya tiene la protección de batería al 80 %, el enchufe es un extra: sirve sobre todo para cortar la corriente si se calienta.

## 6. Para programar

- Código: `app/src/main/java/ar/hubbebe/tablet/`.
  - `MainActivity.java`: pantalla, kiosco, brillo, batería y menú.
  - `LocalApi.java`: API local.
  - `Prefs.java`: ajustes.
- La página puede usar `window.AndroidHub`: `estado()`, `hablar(texto)`, `brillo(porc, minutos)`, `despertar()`, `recargar()`, `version()`.
- Eventos hacia la página:
  - `window` recibe `tablet` (`detail.evento` y `detail.estado`).
  - `window` recibe `hubcomando` (lo que llega por `/comando`).
- La llave de firma (`app/hub-bebe.keystore`) está en el repositorio para que cada versión se instale encima de la anterior. Por eso el repositorio tiene que ser **privado**.
