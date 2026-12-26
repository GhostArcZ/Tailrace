# Countries of addresses

`app/src/main/res/raw/countries.bin` says which country an internet address is registered in, for
the flags in a torrent's Peers tab. It is looked up on the phone: no address is sent anywhere.

Made by `build.py` from [ip-location-db](https://github.com/sapics/ip-location-db)'s
`geo-whois-asn-country` files, version 2.3.2026061719, which are in the public domain (CC0 1.0).
To update it:

```
base=https://cdn.jsdelivr.net/npm/@ip-location-db/geo-whois-asn-country
curl -LO $base/geo-whois-asn-country-ipv4.csv -LO $base/geo-whois-asn-country-ipv6.csv
python3 third_party/countries/build.py geo-whois-asn-country-ipv4.csv geo-whois-asn-country-ipv6.csv \
  app/src/main/res/raw/countries.bin
```

Addresses change hands, so an old table is wrong for a few of them; that shows a wrong flag and
nothing worse.
