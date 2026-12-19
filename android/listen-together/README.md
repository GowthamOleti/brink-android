# Listen together

Brink hosts a single episode from Share → Listen together. Leave the relay field empty for trusted Wi-Fi. The phone serves a temporary HTTP page on its private Wi-Fi IPv4 address. Guests need to be able to reach that address. Some guest networks isolate devices. Anyone who can intercept the link can join.

For remote invitations, run `node server.mjs` from this directory using Node 22 or newer. Keep the adjacent Android assets directory available. The relay listens on 127.0.0.1 at port 8788 by default. Set PORT to override it. Use a dedicated HTTPS origin with a reverse proxy forwarding all paths and the Authorization header. Disable caching and access logging of invitation paths. Restrict POST /rooms to trusted hosts or a private network and rate limit requests. The relay has no user accounts. Enter the origin alone, e.g. `https://listen.example.org`, in Brink and tap Start on relay. No public service is bundled.

The host sends the title, audio URL, position, speed and pause state. Only invite people you trust. Use public feeds only. URL checks cannot detect every private link. The relay keeps up to 128 rooms in memory. Closing the hosting sheet ends the session. Rooms expire after 15 seconds without a host update. Guests load audio from the publisher, which sees their connection. Browser autoplay, codec support, publisher restrictions and dynamically inserted ads can affect synchronization. Guests may need to tap again to start playback.

Run `node --test server.test.mjs` to check playback projection, room access and expiry on loopback.
