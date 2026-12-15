# NEXDINE Backend

Backend del sistema de gestión de restaurantes NEXDINE.

El proyecto contiene únicamente la lógica del servidor, API REST, acceso a datos y modelos de negocio. La interfaz de usuario se encuentra en un repositorio frontend separado.

## Tecnologías

- Java 21
- Spring Boot 3.3.0
- Spring Web
- Spring Data JPA
- PostgreSQL / Supabase
- Stripe Java SDK 34.2.0
- Cloudinary Java SDK 2.5.0
- Lombok

## Requisitos

- Java 21
- Maven 3.6+ (o Maven Wrapper incluido)

## Ejecución

En Windows:

```powershell
.\mvnw.cmd spring-boot:run
```

En Linux/macOS:

```bash
./mvnw spring-boot:run
```

Por defecto, el backend queda disponible en:

```text
http://localhost:8080
```

En Render, Spring utiliza automáticamente la variable `PORT` proporcionada por la plataforma.

## Pruebas

```powershell
.\mvnw.cmd test
```

No requieren base de datos ni credenciales de Cloudinary: validan el
contenido de los archivos, las reglas de imagen, la compensación de errores
y los códigos HTTP.

## Variables de entorno

El archivo `.env.example` contiene la estructura esperada. El archivo `.env` real no debe subirse al repositorio.

Variables principales:

| Variable | Descripción |
|---|---|
| `SUPABASE_DB_URL` | URL de PostgreSQL/Supabase (JDBC o URI `postgresql://`) |
| `SUPABASE_DB_USER` | Usuario de PostgreSQL/Supabase (`postgres.<PROJECT_REF>` en el pooler) |
| `SUPABASE_DB_PASSWORD` | Contraseña de PostgreSQL/Supabase |
| `CORS_ALLOWED_ORIGINS` | Orígenes permitidos para consumir la API |
| `CLOUDINARY_CLOUD_NAME` | Nombre del cloud de Cloudinary |
| `CLOUDINARY_API_KEY` | Clave pública de Cloudinary |
| `CLOUDINARY_API_SECRET` | Secreto de Cloudinary (nunca se expone) |
| `STRIPE_ENABLED` | Habilita Stripe (`true`/`false`; por defecto `false`) |
| `STRIPE_SECRET_KEY` | Clave secreta Stripe; usar `sk_test_...` en pruebas |
| `STRIPE_WEBHOOK_SECRET` | Secreto de firma del endpoint webhook (`whsec_...`) |

### Conexión a Supabase en Render

Para un backend permanente usa **Session pooler (puerto 5432)**, no el
Transaction pooler. Copia la cadena completa desde **Supabase → Connect**.
La forma más segura es configurar una sola variable con usuario y contraseña
incluidos:

```text
SUPABASE_DB_URL=postgresql://postgres.<PROJECT_REF>:<PASSWORD>@aws-<N>-<REGION>.pooler.supabase.com:5432/postgres?sslmode=require
```

También se aceptan `SUPABASE_DB_URL=jdbc:postgresql://...` con
`SUPABASE_DB_USER` y `SUPABASE_DB_PASSWORD` por separado. En ese caso:

- Pooler compartido: usuario `postgres.<PROJECT_REF>`, puerto `5432` (o `6543`
  solo para Transaction pooler).
- Conexión directa (`db.<PROJECT_REF>.supabase.co`): usuario `postgres` **sin**
  sufijo.

`DatabaseEnvironmentPostProcessor` normaliza la URL antes de crear el
DataSource: convierte `postgresql://` a `jdbc:postgresql://`, extrae las
credenciales incluidas en la URL, añade `sslmode=require` y valida que host,
puerto y usuario pertenezcan al mismo modo de conexión. Si detecta una mezcla,
el arranque falla con un mensaje accionable (sin mostrar la contraseña).

Si aparece `FATAL: (ENOTFOUND) tenant/user postgres.<ref> not found` o
`Tenant or user not found`, el pooler no pudo identificar el proyecto: el host,
el puerto y el usuario no salen de la misma cadena de conexión. No es un
problema de contraseña. Vuelve a copiar la cadena desde el panel de Supabase y
elimina de Render cualquier variable duplicada (`DB_URL`, `DATABASE_URL`,
`SUPABASE_DB_USER`, etc.).

Opcionales:

| Variable | Por defecto | Descripción |
|---|---|---|
| `CLOUDINARY_FOLDER` | `nexdine/productos` | Carpeta destino de las imágenes |
| `APP_IMAGEN_MAX_BYTES` | `5242880` | Tamaño máximo de imagen (5 MB) |
| `APP_PEDIDOS_TASA_IMPUESTO` | `0` | Tasa porcentual de impuestos aplicada al subtotal después del descuento (0–100) |
| `STRIPE_CURRENCY` | `cop` | Moneda del cobro en Stripe |
| `STRIPE_TEST_MODE` | `true` | Rechaza claves y webhooks del modo contrario |
| `STRIPE_DEPOSIT_PERCENT` | `30` | Porcentaje de anticipo para pedidos a domicilio (1–100) |

Si faltan las variables de Cloudinary, la aplicación **arranca con normalidad**:
la subida de imágenes por archivo responde `503` con un mensaje que indica el
nombre de las variables faltantes. El resto del sistema, incluido el campo
`imagen` como URL en texto, sigue funcionando.

## Imágenes de productos (Cloudinary)

Las imágenes se validan por su **contenido real** (magic bytes), no por la
extensión ni por el `Content-Type` declarado por el cliente.

| Aspecto | Valor |
|---|---|
| Formatos | JPEG, PNG, WebP |
| Tamaño máximo | 5 MB |
| Carpeta | `nexdine/productos` |
| Identificador | `producto_<uuid>` (único, no sobrescribe) |
| URL persistida | `secure_url` (siempre HTTPS) |

En PostgreSQL se guardan **solo la URL y el `public_id`**; nunca binarios.

### Endpoints de productos

| Método | Ruta | Content-Type | Descripción |
|---|---|---|---|
| POST | `/productos/create` | urlencoded | Crear producto (contrato actual) |
| POST | `/productos/create` | multipart/form-data | Crear producto con imagen |
| PUT | `/productos/{id}` | urlencoded | Editar producto (contrato actual) |
| PUT | `/productos/{id}` | multipart/form-data | Editar producto con imagen |
| DELETE | `/productos/{id}` | — | Eliminar producto y limpiar su imagen |
| GET | `/productos/imagenes/config` | — | Estado de la integración (sin secretos) |

Spring distingue las variantes `urlencoded` y `multipart` de la misma ruta por
el `Content-Type`, por lo que el contrato existente **no se rompe**.

Códigos de error relevantes:

| Código | Causa |
|---|---|
| `400` | Archivo inválido o campos obligatorios incorrectos |
| `413` | Archivo mayor al límite permitido |
| `502` | Fallo de comunicación con Cloudinary |
| `503` | Faltan variables de entorno de Cloudinary |
| `409` | Producto duplicado (mismo nombre normalizado en el restaurante) |

## SKU de productos

Cada producto recibe un identificador comercial **único en toda la base**:

```
INICIALES-CODIGO_RESTAURANTE-CONSECUTIVO     ->  EB-R001-000001
```

| Segmento | Origen | Ejemplo |
|---|---|---|
| Iniciales | Nombre del restaurante, congeladas al asignarlas | `EB` |
| Código | Derivado del id (inmutable), permanente y único | `R001` |
| Consecutivo | Contador transaccional por restaurante, mínimo 6 dígitos | `000001` |

Características:

- El **SKU no reemplaza la llave primaria**: `id` sigue autogenerado por la BD.
- El **frontend nunca elige** el SKU: el controller no lo acepta como parámetro.
- El consecutivo **nunca se reutiliza**, ni siquiera al borrar productos.
- Renombrar el restaurante **no altera** los SKU ya emitidos.
- Si supera 999999 crece sin truncar (`1000000`).

### Prevención de duplicados

Dos productos del mismo restaurante se consideran equivalentes si sus nombres
se normalizan igual (sin tildes, minúsculas, sin símbolos, espacios colapsados).

```
"Hamburguesa Clasica"  ==  " hamburguesa clasica "  ==  "HAMBURGUESA CLASICA"
```

- `POST /productos/create` y `PUT /productos/{id}` responden **409 Conflict**
  si el nombre normalizado ya existe en ese restaurante.
- Restaurantes distintos sí pueden tener productos homónimos.
- Al editar se excluye el producto actual de la comprobación.
- La garantía ante concurrencia la aporta el índice UNIQUE de PostgreSQL,
  no la comprobación previa en Java.

### Estado de la asignación

```http
GET /productos/sku/estado     (solo SUPERADMIN)
```

```json
{
  "restaurantesSinCodigo": 0,
  "restaurantesSinIniciales": 0,
  "migracionCompleta": true,
  "productosSinSku": 0,
  "formato": "GEN-R000-000000"
}
```

La migración de base de datos está en `archivos IA/migracion_sku_duplicados.sql`.

## API

### Autenticación

| Método | Ruta | Descripción |
|---|---|---|
| POST | `/login` | Autentica un usuario y crea la sesión |
| POST | `/api/auth/register` | Registra públicamente una cuenta de cliente e inicia sesión |
| GET | `/logout` | Cierra la sesión actual |
| GET | `/api/auth/check` | Comprueba si existe una sesión activa |
| GET | `/api/auth/me` | Obtiene el usuario autenticado |

### Usuarios

| Método | Ruta | Descripción |
|---|---|---|
| GET | `/api/users` | Lista usuarios autenticados |
| GET | `/api/users/search?id={id}` | Busca un usuario por ID |
| GET | `/users` | Lista usuarios |
| GET | `/users/search?id={id}` | Busca un usuario por ID |
| POST | `/users/create` | Crea un usuario |
| POST | `/users/edit` | Actualiza un usuario |
| POST | `/users/delete` | Elimina un usuario |
| POST | `/users/toggle` | Activa o suspende un usuario |

Las operaciones de administración de usuarios requieren una sesión iniciada con rol `ADMINISTRADOR`.

### Pedidos, mesas y favoritos

Flyway aplica automáticamente las migraciones de `src/main/resources/db/migration/`
al arrancar, antes de que Hibernate valide el esquema. En bases existentes sin
historial de Flyway, se crea una línea base en la versión 1 y se aplican las
migraciones posteriores. Hibernate conserva `spring.jpa.hibernate.ddl-auto=validate`:
el esquema se actualiza únicamente mediante migraciones versionadas.

La tasa de impuestos se configura en porcentaje mediante
`APP_PEDIDOS_TASA_IMPUESTO`; por defecto es `0`. Los impuestos se calculan y
redondean a dos decimales sobre `max(subtotal - descuento, 0)`. El resumen
incluye `subtotal`, `descuento`, `impuestos`, `tasaImpuesto`, `propina`,
`cargos` y `total`.

| Método | Ruta | Acceso | Descripción |
|---|---|---|---|
| GET | `/api/clientes/favoritos` | Cliente autenticado | Lista productos favoritos del perfil |
| POST | `/api/clientes/favoritos/{productoId}` | Cliente autenticado | Guarda un producto disponible como favorito |
| DELETE | `/api/clientes/favoritos/{productoId}` | Cliente autenticado | Quita un favorito |
| GET | `/api/clientes/menus` | Cliente autenticado | Devuelve los restaurantes activos con su slug y ruta pública de menú |
| GET | `/mesas` | Administrador, superadmin o mesero | Lista mesas disponibles para elegir |
| POST | `/api/pedidos/manual` | Personal autenticado | Registra un pedido para una mesa y sus productos |
| POST | `/api/pedidos/invitado?sucursalId={uuid}` | Público | Asocia un pedido en línea a la sucursal elegida (parámetro opcional) |
| GET | `/api/pedidos/activos` | Personal autenticado | Lista pedidos activos de la sucursal/restaurante |
| GET | `/api/pedidos/mesas/{mesaId}/pedidos` | Personal autenticado | Lista pedidos activos de una mesa |
| PUT | `/api/pedidos/{pedidoId}/estado?estado=EN_PREPARACION` | Personal autenticado | Actualiza el estado del pedido |
| GET | `/api/pedidos/activos/eventos` | Personal autenticado | Flujo SSE `pedido-actualizado` con cambios en tiempo real |
| POST | `/api/pedidos/{pedidoId}/items` | Sesión propietaria del pedido invitado | Agrega producto y observación individual (hasta 500 caracteres) |
| POST | `/api/pedidos/{pedidoId}/confirmar` | Sesión propietaria del pedido invitado | Confirma el pedido; recalcula precios, impuestos y cupón en backend |
| GET | `/api/pedidos/{pedidoId}/resumen` | Propietario invitado en su sesión o personal autorizado de la sucursal | Devuelve las líneas, incluidas sus observaciones |
| POST | `/api/cupones/validar` | Público | Valida un código para previsualización; no sustituye la validación al confirmar |
| GET | `/api/cupones/admin` | Administrador o superadministrador | Lista cupones y datos de vigencia/uso |
| POST | `/api/cupones/admin` | Administrador o superadministrador | Crea cupón |
| PUT | `/api/cupones/admin/{id}` | Administrador o superadministrador | Edita propiedades del cupón |
| PATCH | `/api/cupones/admin/{id}/estado?activo={boolean}` | Administrador o superadministrador | Activa o desactiva un cupón |
| DELETE | `/api/cupones/admin/{id}` | Administrador o superadministrador | Elimina únicamente si no tiene usos ni pedidos relacionados |
| PUT | `/api/pedidos/{pedidoId}/pago/metodo?metodo=EFECTIVO` | Propietario invitado o personal autorizado | Selecciona efectivo, tarjeta, contra entrega, transferencia o pago en línea |
| PUT | `/api/pedidos/{pedidoId}/pago/efectivo?montoRecibido=100000` | Propietario invitado o personal autorizado | Registra monto recibido y calcula cambio |
| POST | `/api/pedidos/{pedidoId}/pago/stripe?anticipo=false` | Propietario invitado o personal autorizado | Crea/reutiliza un PaymentIntent y devuelve `clientSecret` |
| DELETE | `/api/pedidos/{pedidoId}/pago` | Propietario invitado o personal autorizado | Cancela el PaymentIntent pendiente sin cancelar el pedido |
| POST | `/api/stripe/webhook` | Stripe (firma obligatoria) | Confirma el pago y actualiza su estado de forma idempotente |
| POST | `/api/pedidos/{pedidoId}/pago/en-linea?monto=50000&referencia=REF123&anticipo=true` | Propietario invitado o personal autorizado | Registra una referencia externa; no valida un cobro real |
| POST | `/api/pedidos/{pedidoId}/pago/confirmar` | Mesero, administrador o superadministrador | Confirma el pago y genera la notificación |
| GET | `/api/pedidos/{pedidoId}/pago` | Propietario invitado o personal autorizado | Consulta método, estado, monto recibido y cambio |

Las observaciones de línea se almacenan en `items_pedido.observaciones` como
texto plano; se normalizan y validan en el servidor. El identificador de pedido
no es suficiente para modificar una orden invitada ni leer su resumen: el
navegador debe conservar la cookie de sesión establecida al crearla. El personal
solo puede consultar resúmenes de pedidos dentro de su contexto de sucursal.

Los cupones con historial no se borran físicamente: la API responde `409` y se
deben desactivar para conservar su referencia en pedidos anteriores. La tabla
`cupones` y sus campos de vigencia/uso ya están definidos en la migración V3;
no se requiere una migración nueva para estas operaciones.

### Registro público de clientes y pagos

`POST /api/auth/register` acepta JSON:

```json
{
  "nombre": "cliente1",
  "contrasena": "secreto1",
  "celular": "3001234567",
  "direccion": "Calle 1",
  "correo": "cliente@example.com"
}
```

El registro crea una cuenta `CLIENTE`, inicia la sesión y rechaza nombres
duplicados o contraseñas menores de 6 caracteres.

### Pagos con tarjeta Stripe

Stripe permanece deshabilitado por defecto, por lo que la aplicación puede
iniciarse sin credenciales Stripe. Para pruebas configura `STRIPE_ENABLED=true`,
una clave secreta `sk_test_...`, `STRIPE_TEST_MODE=true` y el secreto de webhook
que genera Stripe CLI. El backend calcula el importe y crea un PaymentIntent
exclusivamente para tarjeta; no acepta un importe indicado por el cliente. El
anticipo opcional solo aplica a pedidos a domicilio y usa
`STRIPE_DEPOSIT_PERCENT`.

El endpoint de creación devuelve el `clientSecret` para que una interfaz
integrada con Stripe.js capture y confirme la tarjeta. El backend no recibe ni
almacena números de tarjeta. El pedido solo queda `PAGADO` al recibir
`payment_intent.succeeded` con firma válida; los eventos repetidos no duplican
el monto ni las notificaciones.

Para desarrollo local, ejecuta Stripe CLI y configura `STRIPE_WEBHOOK_SECRET`
con el secreto `whsec_...` mostrado por el comando:

```powershell
stripe listen --forward-to localhost:8080/api/stripe/webhook
```

Tarjeta de prueba Stripe: `4242 4242 4242 4242`, fecha futura y cualquier CVC
de tres dígitos. Los errores de configuración responden `503`, los errores
de validación `400` y los fallos de comunicación con Stripe `502`.

El cuerpo de `POST /api/pedidos/manual` usa el formato:

```json
{
  "mesaId": "uuid-de-mesa",
  "nombre": "Cliente de mesa",
  "telefono": "5551234567",
  "observaciones": "Sin hielo",
  "items": [
    { "productoId": "uuid-de-producto", "cantidad": 2, "observaciones": "" }
  ]
}
```

Los estados aceptados son `PENDIENTE`, `CONFIRMADO`, `EN_PREPARACION`,
`LISTO`, `ENTREGADO` y `CANCELADO`. Pedidos `ENTREGADO` y `CANCELADO` dejan
de aparecer en la lista de activos.

## Estructura

```text
NEXDINE_Backend/
├── src/
│   ├── main/
│   │   ├── java/com/restaurant/app/
│   │   │   ├── config/
│   │   │   │   ├── CloudinaryConfig.java
│   │   │   │   ├── CloudinaryProperties.java
│   │   │   │   ├── CorsConfig.java
│   │   │   │   └── SesionScheduler.java
│   │   │   ├── controller/
│   │   │   ├── model/
│   │   │   ├── repository/
│   │   │   ├── services/
│   │   │   │   ├── CloudinaryStorageService.java
│   │   │   │   ├── ImagenProductoValidador.java
│   │   │   │   ├── ProductoImagenService.java
│   │   │   │   ├── SkuService.java
│   │   │   │   ├── SkuUtil.java
│   │   │   │   └── ...
│   │   │   └── RestaurantApplication.java
│   │   └── resources/
│   │       └── application.properties
│   └── test/
│       └── java/com/restaurant/app/
├── .env.example
├── .gitignore
├── DockerFile
├── mvnw
├── mvnw.cmd
└── pom.xml
```

No se incluyen plantillas HTML, Thymeleaf ni archivos del frontend en este repositorio.

## Prueba local (sin Supabase)

Para ver el sistema funcionando en tu equipo sin tocar la base de datos real:

1. Requisitos: JDK 21 (`winget install Microsoft.OpenJDK.21`) y Node.js.
2. Doble clic en `iniciar-local.cmd` (en la carpeta que contiene `NEXDINE_Backend` y `NEXDINE_Frontend`).
3. Se abre http://localhost:5173 con estos usuarios de prueba:

| Usuario | Contraseña | Rol |
|---|---|---|
| superadmin | super123 | Administrador general |
| admin | admin123 | Administrador de sede |
| mesero | mesero123 | Mesero |
| cocina | cocina123 | Cocina |
| cliente | cliente123 | Cliente |

Cómo funciona: el backend arranca con el perfil `local`
(`src/main/resources/application-local.properties`), que usa una base de
datos H2 en memoria cargada con `db/local/semilla-local.sql`. Los datos se
borran al cerrar el backend. Render, Vercel y Supabase no se ven afectados
porque ninguno activa ese perfil.

Manualmente, sin el script:

```
./mvnw spring-boot:run -Dspring-boot.run.profiles=local -Dspring-boot.run.useTestClasspath=true
```

y en `NEXDINE_Frontend`: `npm run dev`.
