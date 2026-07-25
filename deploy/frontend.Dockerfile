ARG NODE_VERSION=23.5.0
FROM node:${NODE_VERSION}-alpine AS builder

# v1 (frontend/)
WORKDIR /app/v1
COPY frontend/package.json frontend/package-lock.json ./
RUN npm ci
COPY frontend/ ./
RUN npm run build

# v2 (frontend2/)
WORKDIR /app/v2
COPY frontend2/package.json frontend2/package-lock.json ./
RUN npm ci
COPY frontend2/ ./
RUN npm run build

FROM nginx:1.27-alpine AS runtime
RUN apk add --no-cache bash git
COPY deploy/nginx.conf /etc/nginx/conf.d/default.conf
# Два корня статики: v1 (дефолт) и v2 (по cookie hg_ui_version / ?ver=v2).
COPY --from=builder /app/v1/dist /usr/share/nginx/html
COPY --from=builder /app/v2/dist /usr/share/nginx/html/v2

EXPOSE 80
