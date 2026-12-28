// This endpoint is only a fixed return redirect. Its parameters never grant access.
Deno.serve((req: Request) => {
  if (req.method !== "GET") return new Response("Method not allowed", { status: 405 });
  return new Response(null, { status: 302, headers: { location: "gastoradar://billing/mercadopago", "cache-control": "no-store" } });
});
