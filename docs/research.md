# Research: from OVinfo (NL) to a German departures app

*November 2026*

## 1. The Dutch OVinfo app

[OVinfo](https://apps.apple.com/app/id1144468923) (Android package `nl.skywave.ovinfo`, by OVapi B.V., first released in 2011, ~800k installs) is a deliberately simple app:

- **Live departures per stop or station** for bus, tram, metro and train, with the minutes until departure.
- **Nearby stops** based on the phone's location.
- **Delays, cancellations and vehicle positions** (how far the vehicle is along its route).
- **Line view**: all stops of a line and where the vehicles are; departures grouped per line at bus/tram/metro stops.
- **Disruption overview**, **bookmarks/favourites** (added in 2.0), quick search by stop, line or operator.
- Accessibility (VoiceOver, dynamic font sizes), dark mode.
- Free with ads; a one-off in-app purchase removes them.

There is no journey planner: it only answers "when does my next bus/train leave?".

## 2. The API behind it: OVapi / KV78Turbo

OVinfo is the official client of [OVapi](https://ovapi.nl), a free REST API at `http://v0.ovapi.nl/` ([docs](https://github.com/koch-t/KV78Turbo-OVAPI/wiki)):

| Endpoint | Returns |
|---|---|
| `/tpc/{timingPointCode}[/departures]` | Passes (departures) at a stop: `TargetDepartureTime`, `ExpectedDepartureTime`, `LinePublicNumber`, `DestinationName50`, `TransportType`, `TripStopStatus` (PLANNED/DRIVING/ARRIVED/PASSED/CANCEL) |
| `/stopareacode/{code}[/departures]` | The same for a group of stops (a station area) |
| `/line/{owner_line_direction}` | Stops of a line plus the vehicles currently on it (`Actuals`) |
| `/journey/{key}` | All stops of a single trip |

The data comes from the Dutch national real-time feed (KV7 timetable + KV8 real-time "passtimes", via NDOV). No API key is needed; batch requests, gzip and a descriptive User-Agent are expected.

## 3. Options for Germany

Germany has no exact OVapi equivalent, but the national DELFI data (all operators' timetables as GTFS plus a nationwide GTFS-Realtime feed) is the counterpart of NDOV. Ways to use it from an app:

| Option | Coverage | Key needed | Status (Nov 2026) |
|---|---|---|---|
| **[Transitous](https://transitous.org/api/)** (MOTIS 2 API, community-run) | All of Germany (DELFI + real-time), plus most of Europe | No | **Works.** Free for open-source, non-commercial apps; needs User-Agent with contact and attribution |
| DB HAFAS (`reiseauskunft.bahn.de/bin/mgate.exe`) | Germany | No | **Shut down** permanently in 2025 |
| DB Navigator / bahn.de APIs via [db-vendo-client](https://github.com/public-transport/db-vendo-client) / `v6.db.transport.rest` | Germany | No | **Unreliable:** unofficial, DB blocks clients (TLS fingerprinting, `OPS_BLOCKED`); the project itself now recommends Transitous |
| DB API Marketplace "Timetables" (IRIS) | Trains only, per station | Yes (registration) | Official, but no buses/trams/U-Bahn |
| Regional APIs (VBB/BVG HAFAS, RMV, EFA of VRR/MVV/VVS…) | One region each | Sometimes | Work, but every region is different |
| Raw DELFI GTFS + GTFS-RT | Germany | Registration | Needs your own server to process |

**Choice: Transitous.** It is the closest match to OVapi: one keyless API for the whole country and all modes, with real-time delays, cancellations, platforms and line colours. During testing it returned live data for Berlin (S-Bahn, U-Bahn), Cologne (ICE/IC, S-Bahn, KVB trams and buses, including cancellations) and rural Brandenburg buses.

### Endpoints used

| Feature | Transitous endpoint | OVapi counterpart |
|---|---|---|
| Stop search | `GET /api/v1/geocode?type=STOP&text=…` | `/stopareacode/` list |
| Nearby stops | `GET /api/v6/map/stops?min=…&max=…&grouped=true` | — |
| Departure board | `GET /api/v6/stoptimes?stopId=…&center=…&radius=30&n=30` | `/tpc/…/departures` |
| Trip with all stops | `GET /api/v6/trip?tripId=…` | `/journey/…` |

`stoptimes` gets the stop's coordinates as a fallback (`center` + `radius`), because stop ids can change when the timetable feeds are updated; this keeps saved favourites working.

### Usage policy obligations (https://transitous.org/api/)

- The source code must be published under an open-source licence (prototype testing before that is fine).
- No commercial use.
- Every request sends a `User-Agent` with app name, version and a contact (the app sends `Abfahrten/<version> (Android; +<repository URL>)`).
- Link to https://transitous.org/sources/ visibly and follow OpenStreetMap attribution (done in the footer of each list and in the About screen).
- Keep the load light: the app refreshes an open departure board every 30 s and the home screen every 90 s, only while visible, and never uses the expensive `/plan` endpoints.

## 4. The Netherlands

*Added November 2026, when the app learned to work in the Netherlands.*

Transitous also covers the Netherlands, from the national **[OpenOV](https://gtfs.openov.nl)** feeds: the timetable of every operator as GTFS (CC0) plus GTFS-Realtime feeds for trains, for all other vehicles and for service alerts. It is the same national data that OVapi (the API behind OVinfo) is built from. So the app uses Transitous for the Netherlands too, rather than a second client for OVapi: one API, one data model, one attribution.

The API calls are the same as for Germany. What differs is how the data looks. These are recorded responses from 2026-11-26 (Amsterdam Centraal, Utrecht Centraal, Amsterdam Leidseplein, an NS Intercity and a train added in real time):

| Aspect | Dutch data | What the app does |
|---|---|---|
| Stop ids | `nl-OpenOV_3980180`, `nl-OpenOV_NL:S:30009577`; big stations also come with ids of other feeds: `de-DELFI_000008400058` (Amsterdam Centraal), `fr-eurostar-…_rotterdam_centraal_station_area`, Flixbus | the country is taken from a country code in the id, else from border outlines; the feed prefix alone is wrong for these stations |
| Stop names | "Amsterdam, Leidseplein" for bus, tram and metro (as in OVapi), "Utrecht Centraal" for stations, "Rotterdam, Rotterdam Centraal", "'s-Gravenhage, Centraal Station" | kept, except the repeated town and the official name of The Hague ("Den Haag") |
| Destinations | always with their town (or a station named after it) | no town lookups. Before, every destination like "Maastricht" cost a reverse-geocoding request, delaying a new board by up to 2.5 s |
| Lines | NS: route name "Intercity" / "Sprinter", train number in `tripShortName`; "ICD 1835", "ECD 9528"; Arriva/Blauwnet line numbers (RS1, RE18, IC23); "Snelbus ipv trein" for rail replacement buses | IC / SPR (as on the platforms), "Snelbus"; trains without a route colour in NS yellow with NS blue |
| Trains added in real time | mode `OTHER`, every name "?", trip id `…:IFF:IC:303531` | named and classified from the train type in the id. When NS replaces a train by cancelling it and adding one at the same time, only the running one is shown |
| Modes | all domestic NS trains, Intercity included, are `REGIONAL_RAIL`; ICD/ECD/ICE are `LONG_DISTANCE` | the filter says "Train" instead of "Regional"; metro instead of U-Bahn |
| Platforms | "5a", "11a" for trains; letters and bays ("B2", "K") for bus and tram | shown as "Spoor 5a" / "Perron B2" in Dutch |
| Alerts | GVB sends both languages in one text: "Tram 5 stopt hier niet. … -- Stop not served by tram 5. …", and cuts the header off after 140 characters | the Dutch half for Dutch readers, the English one for everyone else; a cut-off header is replaced by the full description |
| Real-time | NS trains nearly always; city buses and trams partly | as in Germany: green/red only with real-time data |

The country-specific rules live in `app/src/main/java/io/github/dnicotra/ovinfode/country/` (see the README for how to add another country).

## 5. Italy

*Added November 2026, when the app learned to work in Italy.*

Italy has no national real-time feed like DELFI or OpenOV, and no OVinfo-like API. Transitous covers it with Trenitalia's national timetable plus about forty regional and city feeds ([feed list](https://github.com/public-transport/transitous/blob/main/feeds/it.json)): Trenord, ATM (Milan), ATAC/Roma Mobilità (Rome), Cotral (Lazio), GTT (Turin), ANM and EAV (Naples), TPER (Bologna), ACTV (Venice buses and boats), Autolinee Toscane, AMT (Genoa), STA (South Tyrol), Trentino Trasporti, Sicily, Sardinia and more. Many come through [BusOne](https://busone.app), which processes them and offers real-time data (GTFS-RT, and SIRI for Trenitalia) for non-commercial use, which this app is. So the app uses Transitous for Italy too, with the same API calls.

**Gaps.** Italo (NTV), the second high-speed operator, has no open feed and is missing, so Italo trains do not show at Roma Termini or Milano Centrale. Trenitalia's data has no platforms. Real-time data for Trenitalia could not be checked (the data was recorded at night); GTT buses, Rome and FlixBus had real-time data, most city feeds have none.

What the data looked like on 2026-11-27 (Roma Termini, Milano Duomo and Cadorna, Torino Porta Nuova, Rome buses, a Frecciarossa), and what the app does:

| Aspect | Italian data | What the app does |
|---|---|---|
| Stop ids | `it-trenitalia_08409:station`, `it-Lombardia-ATM_DUOMO M3`, `it-Lazio-Rome_AD12`; only South Tyrol (STA) and DELFI use ids with a country code (`it:22021:2143:0:5235`); Bologna Centrale comes from the Austrian railway data (`at-Railway-…_Pit:22015:116`) | the country comes from the outline of Italy; stops of Italian feeds up to 6 km off it count as Italian (Procida and Capri are missing from the Natural Earth outline). San Marino and the Vatican lie inside it |
| Stop names | in capitals: "ROMA TERMINI", "REGGIO DI CALABRIA CENTRALE", "P.ZA STAZIONE S. PIETRO (FL)", "CITTA' GIARDINO"; ATM all in lower case: "stazione centrale m2 m3", "p.le cim.monumentale via bramante"; codes: GTT "Fermata 252 - PORTA NUOVA", "Fermata 3456 - STATI UNITI CAP" (capolinea), Cotral "ROMA \| Termini FS (Giolitti) # f14637", STA "Roma, Stazione di Roma Termini" | the usual spelling: words capitalised, prepositions in lower case, abbreviations (FS, M3, (MA), XX) and shortened words (P.za, V.le, Staz.ne) kept, "CITTA'" → "Città"; codes removed. Names written with care (Trenord, STA) keep their spelling. Also for stops of Italian feeds abroad (Trenitalia's "ZURIGO HB") |
| Broken text | ATM: "bicocca (universitÃ )" (UTF-8 read as Latin-1); Rome alerts: Windows-1252 quotes as control characters, `&#039;`, `\r\n`, a "(@romamobilita)" signature | repaired for every country; the signature is removed |
| Destinations | towns ("Fiumicino Aeroporto", "Cassino") or places in the same city | no town lookups |
| Lines | Trenitalia: "FR 9490", "REG 12655", "RV 4594" with colours (Frecciarossa red, regional greens); ATM metro "1"–"5" in pure ff0000/73ff01/fcff01 with black text; Rome metro "MEA", "MEB1"; Trenord "S3", "RE80" | regional trains by category ("REG", "RV"; five-digit numbers do not fit a line badge), long-distance trains with their number; M1–M5 in the network map colours; A, B, B1, C |
| Trip numbers | Trenitalia train numbers; Trenord "S3 - 823", "RE_80 - 25510"; buses: internal ids (ATAC "27333574") | train numbers only, without the line |
| Duplicates | Trenitalia has many trains twice, as versions "p" and "v" in the trip id: REG 4594 and RV 4594 at the same time, FR 9308 at 08:20 and 08:25; the "p" REG 4594 runs Roma–Fiumicino back and forth all day. Some trains are also twice as "v" (IC 503 to Savona at 04:40 and 06:05) | the "p" copy is dropped when the "v" one is on the board; double "v" trains are left, as nothing says which one runs |
| Modes | FR/FA/FB/IC/EC/ICN as high-speed or long-distance, REG/RV regional, SFM/MET suburban; Trenord all regional | "Lunga percorrenza", "Regionale", "Metro" in Italian |

## 6. Luxembourg

*Added November 2026, when the app learned to work in Luxembourg.*

Public transport in Luxembourg is free and run as one network: CFL trains, the Luxtram, the buses of the City of Luxembourg (AVL), the regional RGTR buses and TICE in the south. The Administration des transports publics (ATP) publishes the national timetable as GTFS on [data.public.lu](https://data.public.lu/en/datasets/horaires-et-arrets-des-transport-publics-gtfs/), and Transitous uses it (feed `lu-administration-des-transports-publics`), so the app needs no new API.

**No real-time data.** Transitous lists no real-time source for Luxembourg. The ATP offers real-time departures only through the mobiliteit.lu (HAFAS) API, which needs a personal key requested by e-mail ([API mobiliteit.lu](https://data.public.lu/en/datasets/api-mobiliteit-lu)); a key cannot be shipped in an open-source app, and every user requesting their own is not an option. A public GTFS-RT feed was announced years ago but is not available. So the app shows timetable times in Luxembourg, in the neutral colour it uses for any departure without real-time data, and the board adds "timetable only, no real-time data here". Trains that a neighbouring country's feed also carries (DELFI for trains to Trier, SNCF for France, SNCB for Belgium) can still bring real-time data from there.

What the data looks like (recorded responses from 2026-11-26/27: Luxembourg station, the tram and bus stop in front of it, an RE to Trier):

| Aspect | Luxembourg data | What the app does |
|---|---|---|
| Stop ids | `lu-administration-des-transports-publics_000200405020`: HAFAS station numbers whose first digit after `000` is the country (1, 2, 9 Luxembourg; 3 Belgium; 4 France; 5 Germany). DELFI has Luxembourg stations as `lu:25000:…`; the French and Belgian feeds have their own ids for Luxembourg station | the country comes from the id. The Natural Earth outlines put 165 of the 2,521 Luxembourg stops outside Luxembourg, 147 of them in Germany (Vianden, Echternach, Remich, Wasserbillig lie right on the Our, Sûre and Moselle) |
| Stop names | "Esch-sur-Alzette, Gare", "Luxembourg, Gare Centrale"; in the capital "Quarter, Stop" ("Bonnevoie, Rotonde", "Kirchberg, Luxexpo"); Luxembourgish names ("Cents, Waassertuerm"); some with the mode ("Hamilius (Bus)", "Hamilius-Centre (Tram)") | kept as they are, as on mobiliteit.lu; no town lookups needed |
| Lines | trains "RE", "RB", "IC", "TER", "TGV" with the train number in `tripShortName` ("05111"), tram "T1", bus numbers (AVL 1–40, RGTR 100–999). No route colours | kept; all trains are `REGIONAL_RAIL` (the TGV too), so the filter says "Train" |
| Platforms | none | none shown |
| Cross-border trains | the same train comes from up to three feeds, named differently and cut off at their borders: RE 5111 is "RE" to Trier in Luxembourg's feed and "RE11" to Wasserbillig in DELFI; the TER to Nancy is 88520 in the SNCF feed and 88521 to Metz-Ville in Luxembourg's (French trains change number by one where they reverse); TGV 2864 to Paris Est is "TGV" 02865 to Metz | shown once (see the README), with the times of a version with real-time data, the furthest destination and the Luxembourg name. Before, 7 of the 40 departures at Luxembourg station on a weekday morning were duplicates |

Luxembourg speaks Luxembourgish, French and German; the app got a French translation, which also serves cross-border commuters from France and Belgium.

## 7. Belgium

*Added November 2026, when the app learned to work in Belgium.*

Belgium has no single national feed, but each of its four public transport operators publishes open data, and Transitous uses all of them ([feed list](https://github.com/public-transport/transitous/blob/main/feeds/be.json)): **SNCB/NMBS** (national trains, timetable and GTFS-RT), **STIB/MIVB** (Brussels metro, tram and bus, timetable only), **De Lijn** (Flanders, timetable, trip updates and alerts) and **TEC** (Wallonia, timetable, trip updates and alerts). So the app needs no new API.

**Real-time.** STIB has none in Transitous. De Lijn's showed up as expected (17 % of the departures at Gent-Sint-Pieters had real-time data around midnight). SNCB's could not be checked: the data was recorded at night, when only a rail replacement bus had real-time data. SNCB's static timetable has no platforms; whether its real-time feed adds them is open.

**Languages.** Names are translated, and the API's `language` parameter picks the translation. Dutch and French give the names on the signs. German and English give SNCB's bilingual short names: the board of Brussels Central is called "Brus.-/ Brux-Centr." in German and "Brux.-/ Brus-Centr." in English, and destinations read "Antwerpen-Centraal / Anvers-Central" (Dutch first in German, French first in English). Without a language everything is French ("Anvers-Central", "Gand-Saint-Pierre"), which is wrong in Flanders. STIB has French and Dutch ("Gare du Midi" / "Zuidstation"), De Lijn only Dutch, TEC mostly French. The geocoder (search) answers with the name that matched, in any language.

So the app asks in the reader's language when that is Dutch or French, and otherwise in the language of the region the place lies in: Dutch in Flanders, French in Wallonia and in Brussels (where most signs show French first). The regions are generated from Natural Earth's Belgian provinces (`BE-VLG`, `BE-BRU`), next to the country outlines. A trip is asked for in the language of the board it was opened from; without one (after the app was restarted) in French.

What the data looked like (recorded on 2026-11-27 for 08:30: Bruxelles-Central, De Brouckère, Antwerpen-Centraal and its De Lijn stop, Liège-Guillemins, an Intercity Genk–Gent, a TEC bus), and what the app does:

| Aspect | Belgian data | What the app does |
|---|---|---|
| Stop ids | `be-sncb_S8813003` (stations: "S" + UIC number), `be-stib_6`, `be-delijn_gs:delijn:103734`, `be-tec_gs:tec:L2Tguil2` / `be-tec_tec:s-liegeruelle`; Belgian stations also come from other feeds (`nl-OpenOV_stoparea:17794` Brussel-Centraal, `de-DELFI_000008800007` Antwerpen-Centraal) | the country comes from the outline of Belgium; "gs:" is a GTFS namespace, not a country code, so De Lijn stops just off the coast still count as Belgian. Where the simplified outlines overlap at a border, the feed's country wins |
| SNCB lines | `displayName` "IC 2003", "L 4978", "P 7445", "EC 9215" (type and train number), S trains "S1"…"S81" with colours; EC trains to the Netherlands are `REGIONAL_RAIL`, a few IC trips `SUBURBAN` | the type is the line (IC, L, P, EC), the number is shown in the trip view; EC is long-distance, IC/L/P are "train" |
| STIB | headsigns in capitals and abbreviated: "GARE DU MIDI", "DE BROUCKERE", "HOP. MILITAIRE", "WESTLAND SHOP."; the final stop has the proper name ("Hôpital Militaire") | the final stop's name instead of a headsign in capitals |
| De Lijn | stops named "Town Stop" with the platform: "Antwerpen Centraal Station perron 2", "Antwerpen Roosevelt perron B3" (the platform is also in the data); headsigns as on the vehicles ("Deurne Silsburg" to the stop "Borsbeek Silsburg") | the platform is removed from names, so a station's platforms share one name (and search shows it once) |
| TEC | the town in capitals, without accents: "LIEGE Gare des Guillemins (Tram)", "CHARLEROI Tirou (M)", "MONT-SUR-MARCHIENNE Place"; 1.3 % of the 15,910 stop names all in capitals ("TOURNAI SNCB"); agency "LETEC"; bus bays A–F as platforms; FlixBus copies the style ("CHARLEROI Gare Centrale") | "Liège, Gare des Guillemins (Tram)": the town written normally, with accents for the localities with the most stops (Liège, Châtelet, La Louvière, Grâce-Hollogne…; a list, since the feed has none), names all in capitals left alone; operator "TEC". Also for TEC's stops abroad ("AACHEN Bushof") |
| Trip numbers | SNCB train numbers; De Lijn and TEC internal run numbers ("224", "1") | train numbers only |
| Destinations | stations named after their town, "Town Stop", "TOWN Stop", Brussels places | no town lookups |
| Foreign destinations | "Rotterdam Centraal (NL)", "Luxembourg (LU)", "Lille Flandres (FR)" | kept, as on SNCB's boards |

**Limits.** On boards outside Belgium the reader's language is used, so in German the SNCB trains at Aachen go to "Luik-Guillemins / Liège-Guillemins" (the German DB trains have their own names). Localities missing from the accent list (small Walloon villages) are written without accents.

## 8. France

*Added November 2026, when the app learned to work in France.*

France has no OVinfo-like API either, but its open data is among the most complete in Europe: the national access point [transport.data.gouv.fr](https://transport.data.gouv.fr) lists the timetable of almost every network, and Transitous uses some two hundred of them ([feed list](https://github.com/public-transport/transitous/blob/main/feeds/fr.json)). The ones that matter most: **SNCF** (`fr-horaires-sncf`: TGV INOUI, OUIGO, Intercités and every TER, with real-time data), **Île-de-France Mobilités** (`fr-reseau-urbain-et-interurbain-dile-de-france-mobilites`: Paris metro, RER, Transilien, trams and buses, with real-time data for most of them), the regional TER and coach networks (Hauts-de-France, BreizhGo, ZOU !, Fluo, Lio…), the city networks (TCL Lyon, Tisséo Toulouse, RTM Marseille, TBM Bordeaux, Ilévia Lille, Naolib Nantes, STAR Rennes, Lignes d'Azur Nice…), Trenitalia France, Eurostar, the Spanish AVE and FlixBus/BlaBlaCar Bus. So the app needs no new API.

**Real-time.** Nearly every SNCF train and most of the Paris metro, RER and bus departures had real-time data at 06:00 on a Friday; so did TCL's trams and buses, Tisséo and Naolib. TCL's metro and some Paris night buses had none.

What the data looked like on 2026-11-27 around 06:00 local time (Paris Gare de Lyon in both feeds, Paris Nord, Lyon Part-Dieu in the SNCF and TCL feeds, Strasbourg, Toulouse Matabiau, Nantes Commerce, the stops of Lille, Marseille, Bordeaux, Reims, Mulhouse, Rennes and Nice), and what the app does:

| Aspect | French data | What the app does |
|---|---|---|
| Stop ids | `fr-horaires-sncf_FR::LMU:6451bcf0-…:` (SNCF stop areas), `fr-reseau-urbain-et-interurbain-dile-de-france-mobilites_IDFM:73626`, `fr-lyon-tcl_S5520`; Strasbourg in DELFI as `de-DELFI_fr:24067:1284`; French stations also in the Swiss, Belgian, Dutch, Eurostar and Trenitalia feeds | the country from a "fr:" prefix, else from the outline of metropolitan France and Corsica (the overseas departments are left out). Luxembourg's ids already said "France" for stops across the border |
| SNCF lines | `displayName` "TGV INOUI 6641", "OUIGO 7829", "TGV Lyria 9761", "OUIGO_TC 7601" (Ouigo Train Classique), "IC 4300", "ICN 3753", "TER 889652" (TER numbers have up to six digits), coaches "TER 44504" as buses; no route colours | the product is the line, as on the station boards (TGV, OUIGO, Lyria, IC, IC Nuit, TER), the number goes with the trip; TGV/OUIGO/IC are long-distance, TER regional |
| Regional TER feeds | Hauts-de-France names its lines ("K14", "C17"), BreizhGo uses the route as name ("Paris - Chartres - Le Mans") | K14 kept, BreizhGo's routes become "TER" |
| Headsigns | SNCF sends none: only the final stop, "Paris Gare de Lyon Hall 1 - 2" for trains to Paris; RER and Transilien send the mission code ("UZAR", "VOLA", "GAMO"), as on the platform displays | the final stop's name, without the hall; instead of a mission code, the final stop ("Cergy le Haut"), the code becomes the trip number |
| Paris lines | RER "A"–"E" and Transilien "H"–"V" as `REGIONAL_RAIL`, agency "RER"/"Transilien"; metro "1"–"14" with the network colours; trams "T3a" | "RER A" and the Transilien letter as suburban trains, filter "RER/Transilien"; metro "M1"–"M14" |
| Trip numbers | SNCF train numbers; RER A "UZAR03" (mission and counter), RER D "126603", "153602-153603"; the metro "RATP"; TCL "REF~250426~181226~Itinéraire nominal complet"; bus ids | train numbers and missions only |
| Stop names | written normally almost everywhere ("Gare de Lyon", "Commerce", "Part-Dieu Servient", IDFM without the town); in capitals without accents in Reims ("REPUBLIQUE", "SAINT-REMI") and Mulhouse ("PARC WALLACH"), the town in capitals first in Mulhouse and with Lio ("MULHOUSE - Zoo", "TOULOUSE - Pont Matabiau"); "Strasbourg Bahnhof" in DELFI; "Estación de tren Marseille St Charles" in the AVE feed; Ilévia drops accents in lower case too ("Square Des Meres") | capitals written normally with the French small words in lower case and the accents of common words restored ("République", "Saint-Rémi", "Cimetière de l'Est"), abbreviations (SNCF, CHU, ZAC) kept; "Mulhouse, Zoo"; "Strasbourg", "Marseille St Charles". Accents missing in lower case cannot be guessed |
| Destinations | towns, stations named after them, or places in the same city ("Château de Vincennes", "La Défense") | no town lookups |
| Duplicates | Trenitalia's Frecciarossa Paris–Lyon–Milan comes from Trenitalia France ("FR" to "Paris-Gare-de-Lyon", real-time data, no train number) and from the Italian timetable ("FR 6648", no real-time data) at the same time; trains in several feeds (SNCF, regional TER feeds, Eurostar, SNCB) share their numbers | the two Frecciarossa shown once, with the French times and the Italian name and number; the others merged by train number as before |
| Alerts | Île-de-France Mobilités in HTML: "<p>P&#233;riode : …<br><br>Dates : …</p>" | markup turned into line breaks, for every country |
| Operators | "SNCF VOYAGEURS"; IDFM's bus operators by area ("Seine Orly", "Rive Droite") | "SNCF"; the others as sent |

**Limits.** Paris Gare de Lyon is two stops in search: the Île-de-France one (RER, metro, buses) and the SNCF one (TGV, TER); each board only shows its own feed's departures. Italo-like gaps: none found, but SNCF's TER platforms appear only shortly before departure (as in the stations), and some TGV come with a hall ("Hall 1") instead of a track until then.

## 9. National APIs and stops in several timetables

*Added November 2026, after the question whether the app should use a country's own API where there is one, such as OVapi in the Netherlands.*

**Departures: Transitous stays.** OVapi (`v0.ovapi.nl`) still answers without a key. But it has only buses, trams, metros and ferries (no NS trains), and its `/journey/` and `/line/` endpoints returned nothing, so it could only replace departure boards. Its stops share no ids with Transitous's. On Monday 2026-11-30 around 09:30, at 12 big Dutch bus stations, OVapi marked 73 % of the departures as real-time, against 31 % in Transitous; the gap is in the OpenOV GTFS-Realtime feed that Transitous reads, not in Transitous. But for those journeys OVapi's planned times ran 1–4 minutes later than the published timetable. Against the vehicles' GPS positions, on 28 departures the bus left more than a minute before OVapi's time in 11 cases and never before Transitous's time; Transitous's times were early instead, by over two minutes for 6 of the 28. Belgium's iRail (`api.irail.be`, keyless) does add something: platforms for every SNCB train (Bruxelles-Central: 59 of 59; Transitous's SNCB data has none). The NS, DB, mobiliteit.lu, SNCF and Île-de-France APIs need a personal key.

**Stops: the national timetable is already in Transitous.** The positions and names OVapi has come from the same national stop registry as the OpenOV timetable in Transitous. The trouble is elsewhere. Asked for the stops of an area (`map/stops?grouped=true`) or searched for one (`geocode`), Transitous answers with one stop per group of stops it considers one place, and it often picks a copy from another timetable to stand for the group, with that copy's name and position. Recorded on 2026-11-30:

| Place | Shown as (feed) | What it is |
|---|---|---|
| Maastricht station | "Maastricht (NL)" (SNCB) and "Maastricht" (European Sleeper) | one station, twice; the Dutch "Maastricht" not listed |
| Maastricht bus station | "Maastricht (International Bus Station)" (FlixBus), 160 m away on the other side of the station; in search "Maastricht, Station (Bus)" at FlixBus's position | Arriva's bays in front of the station; the board mixed the city buses, De Lijn's and TEC's buses to Belgium, FlixBus and trains |
| Amsterdam, Utrecht, Eindhoven, Venlo, Enschede Centraal | "… Centraal" from DELFI (the German timetable) | the Dutch station a few dozen metres away |
| Amsterdam, Utrecht, Arnhem, Rotterdam bus stations | FlixBus's stops ("Amsterdam Central Station (Bus stop H)") | GVB's, Qbuzz's, Breng's, RET's stops |
| Köln Hbf | "Köln Hauptbahnhof" (Austrian railway data) | DELFI's Köln Hbf |
| Aachen | SNCB's "Aachen Hbf (DE)", TEC's "AACHEN Normaluhr" | DELFI's stops |

So the app now asks for every stop and platform of every feed (`grouped=false`, 1–3 KiB for 500 m in a city centre) and builds the list itself (`data/LocalStops.kt`):

- A stop belongs to its country's own timetable ("national") when the feed's country code is the country it lies in: OpenOV in the Netherlands, DELFI and its regional feeds in Germany, SNCB/STIB/De Lijn/TEC in Belgium, and so on. Feeds of other countries are copies there, and international operators' feeds (`eu-…`, FlixBus, BlaBlaCar, Eurostar, ShowMeBus) are stops of their own.
- National stops are listed as their timetable defines them: the platforms of a station as one stop (its parent station; at Maastricht `stoparea:17969` for the trains, `NL:S:66590640` for the buses), at the platforms' position.
- Copies from other countries' timetables, and operators' train stops (Eurostar, FlixTrain, European Sleeper), are left out where a national stop lies within 80 m. The API lists their departures with the national stop.
- Operators' coach stops stay as stops of their own (unless a national stop nearby has exactly their name). Their boards show only their coaches, and coaches farther than 60 m from a national stop are left off its board. Where FlixBus stops at the bus station itself (Enschede, 1 m), its coaches stay on that board too. FlixBus's stops are not always on the national boards (Utrecht and Rotterdam keep them apart), so leaving them out of the list would lose them.
- Stops with the same name are listed once, except a train station and a tram, metro or bus stop named like it: Rotterdam Centraal's trains and RET's "Rotterdam, Rotterdam Centraal" have separate boards. Amsterdam Centraal's GVB areas (metro, trams, buses, ferries) share one board.
- Search results from other feeds are replaced by the national stop they stand for: the one within 300 m with the same name, else the most words in common, else the closest. This takes one extra request per area, for the first eight results, and the answers are kept.

**Stops that share a board.** Transitous puts on a stop's board its own departures and those of all stops with a similar name. At Aachen Hbf the German timetable has the station (`de:05334:1008`, "Aachen, Hbf") and the bus station (`de:05334:1007`). Four of the bus station's platforms are also named "Aachen, Hbf", the others "Aachen, Hauptbahnhof (Bus)", and the regional AVV feed has them once more. So every one of these stops gets the same board, trains and buses (recorded on 2026-12-01: 23 of 23 departures alike). The app listed "Aachen Hbf" twice and "Aachen Hbf (Bus)" once, all with that board. Now:

- Platforms of one place of the German stop register (`de:05334:1007:1:1` and `…:2:2` are place `de:05334:1007`) are one stop even where DELFI sends no parent station, named as most of them are. Here that is "Aachen Hbf (Bus)". The register's places can't be asked for themselves (the API answers 404 for `de:05334:1007`); a platform stands for them.
- Stops within 300 m whose names are alike or share a station word ("München Hbf", "Hbf Süd") are compared by their boards, the closest eight. A stop whose departures, up to the time both boards reach, are all on another one's board is not listed. The stop kept is the national one with trains and the most platforms, at the distance of the closest. "Also here" leaves such stops out too. This takes one request per stop compared, and the boards are kept for 15 s, so the home screen's previews don't load them again.
- A stop that serves only buses shows only buses from farther than 60 m: "Aachen Hbf (Bus)", where it is listed without the station, no longer shows the station's trains.

Stops with different boards stay apart: Rotterdam Centraal's trains and RET's "Rotterdam, Rotterdam Centraal", Maastricht's station and bus station, Paris Gare de Lyon's SNCF and Île-de-France stops. Where Transitous puts a station complex on one board (Amsterdam Centraal with GVB's trams, metros and buses, München Hbf), it is listed once.

**Limits.** Amsterdam Centraal's IJ ferries have a board of their own, but GVB's stops are all called "Amsterdam, Centraal Station" and one ferry pier lies 51 m from the bus station, so they are folded into the station like the trams. Favourites saved before keep their old stop: a starred FlixBus stop that stood for Maastricht's bus station now shows only FlixBus, and "Also here" leads to the bus station. Countries without rules of their own (Switzerland, Austria) count every feed except those of the six countries and the operators as national.

## 10. Vehicle positions

*Added December 2026, for the trip map.*

Transitous's API has no vehicle positions: its live map (`/api/v6/map/trips`) moves vehicles along their shapes from the (real-time) stop times. With `detailedLegs=true`, `/api/v6/trip` returns the trip's shape (`legGeometry`, a Google polyline with precision 6, 2–14 KB gzipped). Some SNCB trips only have straight lines from stop to stop.

GPS positions come from the operators' public GTFS-Realtime feeds. Transitous's feed lists name the real-time sources it uses. Some are vehicle positions, and some operators publish them next to their trip updates. `tools/vehicle_feeds.py` collects the candidates and keeps those that answer without a key, hold vehicles with trip ids, are fresh, and are at most 600 KB. For a few vehicles of each, it also checks that Transitous's departure boards near them list their trips under the same ids. On 2026-12-01 that gave:

| Feed | Vehicles | Size (gzip) | Median age |
|---|---|---|---|
| OpenOV (Dutch buses, trams and metros; no trains: none of 84 NS departures at three stations was in it) | 3,690 | 183 KB | 17 s |
| TEC (Wallonia) | 874 | 167 KB | 12 s |
| BusOne: GTT Turin, Cotral, Tuscany, Trentino, STA, Verona, Busitalia Veneto, ACTV buses, Bari, Parma, START Romagna, GrandaBus | 55–789 each | 2–41 KB | 4 s – 4 min |
| Dieppe (transport.data.gouv.fr) | 8 | < 1 KB | 2.5 min |

There are none for Germany (DELFI's real-time feed has no positions), Luxembourg, SNCB, STIB and De Lijn (its `vehicle-position` path answers 404), nor for most French networks, whose real-time feeds hold trip updates only. The trip ids are those of the timetables Transitous uses, so the app finds a vehicle by the part of the Transitous trip id after date, time and feed (`20261201_10:04_nl-OpenOV_403506069` → `403506069`, service day `20261201`).

Live check on 2026-12-01 at 10:15: three running Dutch buses chosen at random were 0, 7 and 10 m from their trip's shape by GPS. Positions estimated from their real-time times were 140–350 m away.

On the map the vehicle is shown:

- **by GPS (blue)** when its operator sent a position less than 5 minutes old, with its age; BusOne's are often 3–4 minutes old;
- **else estimated from real-time times (green)**: at a stop between arrival and departure, else between two stops in proportion to the time elapsed, along the shape; each stop is placed where the shape passes closest, never before the previous stop, so lines that loop or turn back keep their stops in order;
- **else estimated from the timetable (grey)**, the same way with the planned times.

The colours follow the app's: green for real-time data, neutral for timetable only; blue is new, for measured positions. The GPS feed is loaded only while a trip map is open and the trip may be running (15 minutes before its first departure until 15 minutes after its last arrival). It is loaded at most every 20 s, conditionally (ETag), because one feed holds a whole network.
