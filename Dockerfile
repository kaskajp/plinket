FROM python:3.12-alpine
RUN apk add --no-cache nginx && mkdir -p /site/build && chown nginx:nginx /site/build
WORKDIR /site
COPY scripts/requirements-site.txt scripts/
RUN pip install --no-cache-dir -r scripts/requirements-site.txt
COPY scripts/build-site.py scripts/
COPY docs/ docs/
COPY nginx.conf /etc/nginx/nginx.conf
USER nginx
EXPOSE 8080
HEALTHCHECK --interval=30s --timeout=5s --start-period=15s CMD wget -q -O /dev/null http://127.0.0.1:8080/ || exit 1
CMD ["sh", "-ec", "python3 scripts/build-site.py --production && exec env -i /usr/sbin/nginx -e stderr -g 'daemon off;'"]
