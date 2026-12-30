ARG NODE_VERSION=23.5.0
FROM node:${NODE_VERSION}-alpine AS builder

WORKDIR /app
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

FROM nginx:1.27-alpine AS kubernetes

COPY deploy/nginx.conf /etc/nginx/conf.d/default.conf
RUN sed -i -e 's/^    listen 80;$/    listen 8080;/' \
    -e 's|http://backend:8080/api/|http://control-plane:8080/api/|' /etc/nginx/conf.d/default.conf \
    && grep -q '^    listen 8080;$' /etc/nginx/conf.d/default.conf \
    && grep -Fq 'proxy_pass http://control-plane:8080/api/;' /etc/nginx/conf.d/default.conf
COPY deploy/k8s-split/frontend/nginx.conf /etc/nginx/nginx-kubernetes.conf
COPY --from=builder /app/dist /usr/share/nginx/html

USER 101:101
EXPOSE 8080
ENTRYPOINT ["nginx"]
CMD ["-c", "/etc/nginx/nginx-kubernetes.conf", "-g", "daemon off;"]

FROM nginx:1.27-alpine AS runtime
RUN apk add --no-cache bash git
COPY deploy/nginx.conf /etc/nginx/conf.d/default.conf
COPY --from=builder /app/dist /usr/share/nginx/html

EXPOSE 80
