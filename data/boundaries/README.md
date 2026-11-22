# Germany Boundary

`germany_vg250_sta.geojson` is the static Germany routing-area boundary used by
the GraphHopper backend and frontend map overlay.

Source: Bundesamt fuer Kartographie und Geodaesie (BKG), VG250 WFS,
`vg250:vg250_sta` layer, CRS `EPSG:4326`.

Fetch command:

```bash
curl -L 'https://sgx.geodatenzentrum.de/wfs_vg250?service=WFS&version=2.0.0&request=GetFeature&typeNames=vg250:vg250_sta&srsName=EPSG:4326&outputFormat=json' \
  -o data/boundaries/germany_vg250_sta.geojson
```

© [BKG](https://www.bkg.bund.de) (2026) [dl-de/by-2-0](https://www.govdata.de/dl-de/by-2-0).
[Data sources](https://sgx.geodatenzentrum.de/web_public/gdz/datenquellen/datenquellen_vg_nuts.pdf) ·
[VG250 service and license terms](https://gdz.bkg.bund.de/index.php/default/wfs-verwaltungsgebiete-1-250-000-stand-01-01-wfs-vg250.html).

The file is the original GeoJSON response. The web planner simplifies the
boundary for display.
