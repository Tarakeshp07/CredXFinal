# syntax=docker/dockerfile:1.7
#
# Builds the Angular SPA and serves it from nginx, which also reverse-proxies
# /api to the backend service (see nginx.conf).

# ---- build --------------------------------------------------------------
FROM node:20-alpine AS build
WORKDIR /app

# Copy only the manifests first so the install layer is cached until
# dependencies change.
COPY package.json package-lock.json ./

# ci, not install: it installs exactly what the lockfile pins, so the image
# gets the same dependency tree the app was developed and tested against.
#
# --legacy-peer-deps is required, and is not papering over a local mistake:
# this dependency set has a real peer conflict (@angular/animations pins an
# exact @angular/core, which npm 7+ strict peer resolution cannot reconcile
# with the versions @angular/material and @angular-devkit/build-angular pull
# in). npm resolves it the same way locally. Removing this flag fails the
# build with ERESOLVE. Worth revisiting on the next Angular upgrade.
RUN npm ci --legacy-peer-deps

COPY . .
# production is already angular.json's defaultConfiguration; stated explicitly
# because defaults are exactly the kind of thing that changes under you.
RUN npx ng build --configuration production

# ---- runtime ------------------------------------------------------------
FROM nginx:1.27-alpine AS runtime

COPY nginx.conf /etc/nginx/conf.d/default.conf

# The `application` builder (Angular 17+) writes assets into a `browser/`
# SUBDIRECTORY of angular.json's outputPath - not to outputPath itself. Copying
# the parent directory yields an nginx with no index.html at its root, and it
# fails at RUNTIME with a 403, not at build time. The trailing slashes matter.
COPY --from=build /app/dist/dispatchhub-frontend/browser/ /usr/share/nginx/html/

EXPOSE 80

# 127.0.0.1, not localhost: busybox wget resolves localhost to ::1 first, and
# this nginx only listens on IPv4, so the probe gets "connection refused" and
# the container reports unhealthy while serving traffic perfectly well.
HEALTHCHECK --interval=15s --timeout=5s --start-period=10s --retries=3 \
    CMD wget --quiet --tries=1 --spider http://127.0.0.1/ || exit 1
