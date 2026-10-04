# Reglas del proyecto

## Ficheros temporales
- Todos los ficheros temporales o de trabajo (tests ad-hoc, logs, classpath dumps, scripts desechables, etc.) se guardan SIEMPRE bajo `data/tmp/` dentro del proyecto.
- NUNCA escribir ficheros temporales en ubicaciones externas (p. ej. `/tmp`, `/tmp/opencode`, `~/`).
- Si `data/tmp/` no existe, crearlo antes de usarlo.
