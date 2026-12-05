# syntax=docker/dockerfile:1
FROM --platform=$BUILDPLATFORM node:22-bookworm-slim AS build
WORKDIR /build
COPY package.json yarn.lock ./
RUN yarn install --frozen-lockfile --non-interactive
COPY index.html tsconfig.json vite.config.ts ./
COPY src ./src
RUN yarn build

FROM nginx:stable-alpine
ENV NGINX_ENTRYPOINT_LOCAL_RESOLVERS=1 \
    NGINX_ENVSUBST_FILTER="^(NGINX_LOCAL_RESOLVERS|SUMMER_BACKEND_UPSTREAM|SUMMER_PUBLIC_SCHEME)$" \
    SUMMER_BACKEND_UPSTREAM=summer-manage-server:8080 \
    SUMMER_PUBLIC_SCHEME=http
COPY deploy/nginx.conf.template /etc/nginx/templates/default.conf.template
COPY --from=build /build/dist/ /usr/share/nginx/html/
