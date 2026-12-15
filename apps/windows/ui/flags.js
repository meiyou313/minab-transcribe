(function () {
  const H3 = (c1, c2, c3) =>
    `<rect width="24" height="5.4" fill="${c1}"/><rect y="5.3" width="24" height="5.4" fill="${c2}"/><rect y="10.6" width="24" height="5.4" fill="${c3}"/>`;
  const V3 = (c1, c2, c3) =>
    `<rect width="8" height="16" fill="${c1}"/><rect x="8" width="8" height="16" fill="${c2}"/><rect x="16" width="8" height="16" fill="${c3}"/>`;
  const H2 = (c1, c2) =>
    `<rect width="24" height="8" fill="${c1}"/><rect y="8" width="24" height="8" fill="${c2}"/>`;
  const NORDIC = (bg, cross) =>
    `<rect width="24" height="16" fill="${bg}"/><rect x="6.5" width="3.2" height="16" fill="${cross}"/><rect y="6.4" width="24" height="3.2" fill="${cross}"/>`;

  const FLAGS = {
    IR: H3("#239F40", "#FFFFFF", "#DA0000") + '<circle cx="12" cy="8" r="1.7" fill="#DA0000"/>',
    US: '<rect width="24" height="16" fill="#FFFFFF"/><path d="M0 0h24v2.3H0zm0 4.6h24v2.3H0zm0 4.6h24v2.3H0zm0 4.5h24V16H0z" fill="#B22234"/><rect width="10.5" height="8.5" fill="#3C3B6E"/><circle cx="3" cy="2.5" r="0.6" fill="#FFF"/><circle cx="5.5" cy="2.5" r="0.6" fill="#FFF"/><circle cx="8" cy="2.5" r="0.6" fill="#FFF"/><circle cx="4.2" cy="4.5" r="0.6" fill="#FFF"/><circle cx="6.8" cy="4.5" r="0.6" fill="#FFF"/><circle cx="3" cy="6.5" r="0.6" fill="#FFF"/><circle cx="5.5" cy="6.5" r="0.6" fill="#FFF"/><circle cx="8" cy="6.5" r="0.6" fill="#FFF"/>',
    GB: '<rect width="24" height="16" fill="#012169"/><path d="M0 0l24 16M24 0L0 16" stroke="#FFF" stroke-width="2.6"/><path d="M0 0l24 16M24 0L0 16" stroke="#C8102E" stroke-width="1.1"/><path d="M12 0v16M0 8h24" stroke="#FFF" stroke-width="4.2"/><path d="M12 0v16M0 8h24" stroke="#C8102E" stroke-width="2.2"/>',
    SA: '<rect width="24" height="16" fill="#006C35"/><rect x="5" y="6.2" width="14" height="1.5" rx="0.7" fill="#FFF"/><rect x="6" y="9.3" width="12" height="1" rx="0.5" fill="#FFF"/>',
    TR: '<rect width="24" height="16" fill="#E30A17"/><circle cx="10" cy="8" r="3.4" fill="#FFF"/><circle cx="10.9" cy="8" r="2.7" fill="#E30A17"/><polygon points="14.2,8 15.8,7.4 15.3,9 16.4,8 15.3,7" fill="#FFF"/>',
    AZ: H3("#00B5E2", "#EF3340", "#509E2F") + '<circle cx="11.6" cy="8" r="2" fill="#FFF"/><circle cx="12.2" cy="8" r="1.5" fill="#EF3340"/>',
    IQ: H3("#CE1126", "#FFFFFF", "#000000") + '<circle cx="12" cy="8" r="1.4" fill="#007A3D"/>',
    FR: V3("#0055A4", "#FFFFFF", "#EF4135"),
    DE: H3("#000000", "#DD0000", "#FFCE00"),
    ES: '<rect width="24" height="4" fill="#AA151B"/><rect y="4" width="24" height="8" fill="#F1BF00"/><rect y="12" width="24" height="4" fill="#AA151B"/><circle cx="7.5" cy="8" r="1.6" fill="#AA151B"/>',
    IT: V3("#009246", "#FFFFFF", "#CE2B37"),
    PT: '<rect width="9.5" height="16" fill="#006600"/><rect x="9.5" width="14.5" height="16" fill="#FF0000"/><circle cx="9.5" cy="8" r="2.5" fill="#FFCC00"/>',
    RU: H3("#FFFFFF", "#0039A6", "#D52B1E"),
    UA: H2("#0057B7", "#FFD700"),
    IN: H3("#FF9933", "#FFFFFF", "#138808") + '<circle cx="12" cy="8" r="1.7" fill="none" stroke="#000080" stroke-width="0.9"/>',
    PK: '<rect width="6" height="16" fill="#FFFFFF"/><rect x="6" width="18" height="16" fill="#01411C"/><circle cx="14.5" cy="8" r="3" fill="#FFF"/><circle cx="15.5" cy="7.4" r="2.4" fill="#01411C"/>',
    CN: '<rect width="24" height="16" fill="#DE2910"/><circle cx="5" cy="4.5" r="1.8" fill="#FFDE00"/><circle cx="8.5" cy="2.6" r="0.6" fill="#FFDE00"/><circle cx="9.5" cy="4.5" r="0.6" fill="#FFDE00"/><circle cx="8.5" cy="6.6" r="0.6" fill="#FFDE00"/>',
    HK: '<rect width="24" height="16" fill="#DE2910"/><circle cx="12" cy="8" r="2.8" fill="#FFF"/>',
    JP: '<rect width="24" height="16" fill="#FFFFFF"/><circle cx="12" cy="8" r="4.2" fill="#BC002D"/>',
    KR: '<rect width="24" height="16" fill="#FFFFFF"/><path d="M12 4.5a3.5 3.5 0 0 1 0 7 1.75 1.75 0 0 1 0-3.5 1.75 1.75 0 0 0 0-3.5z" fill="#CD2E3A"/><path d="M12 11.5a3.5 3.5 0 0 1 0-7 1.75 1.75 0 0 0 0 3.5 1.75 1.75 0 0 1 0 3.5z" fill="#0047A0"/>',
    ID: H2("#FF0000", "#FFFFFF"),
    MY: '<rect width="24" height="16" fill="#FFF"/><path d="M0 0h24v2.3H0zm0 4.6h24v2.3H0zm0 4.6h24v2.3H0zm0 4.5h24V16H0z" fill="#CC0001"/><rect width="11" height="9" fill="#010066"/><circle cx="5.2" cy="4.5" r="2.2" fill="#FFCC00"/><circle cx="6" cy="4.5" r="1.8" fill="#010066"/>',
    VN: '<rect width="24" height="16" fill="#DA251D"/><polygon points="12,3.8 13.1,7 16.5,7 13.7,9 14.8,12.2 12,10.2 9.2,12.2 10.3,9 7.5,7 10.9,7" fill="#FFCD00"/>',
    TH: '<rect width="24" height="16" fill="#A51931"/><rect y="2.7" width="24" height="10.6" fill="#F4F5F8"/><rect y="5.3" width="24" height="5.4" fill="#2D2A4A"/>',
    LA: '<rect width="24" height="16" fill="#CE1126"/><rect y="4" width="24" height="8" fill="#002868"/><circle cx="12" cy="8" r="2.7" fill="#FFF"/>',
    MM: H3("#FECB00", "#34B233", "#EA2839") + '<polygon points="12,4.5 13,7.3 15.8,7.3 13.5,9 14.4,11.6 12,10 9.6,11.6 10.5,9 8.2,7.3 11,7.3" fill="#FFF"/>',
    KH: '<rect width="24" height="16" fill="#032EA1"/><rect y="4" width="24" height="8" fill="#E00025"/><rect x="8" y="6" width="8" height="4" rx="0.8" fill="#FFF"/>',
    BD: '<rect width="24" height="16" fill="#006A4E"/><circle cx="10.8" cy="8" r="4" fill="#F42A41"/>',
    LK: '<rect width="24" height="16" fill="#FFBE29"/><rect x="2" y="2" width="4" height="12" fill="#00534E"/><rect x="6" y="2" width="4" height="12" fill="#EB7400"/><rect x="11" y="2" width="11" height="12" fill="#8D153A"/>',
    NL: H3("#AE1C28", "#FFFFFF", "#21468B"),
    SE: NORDIC("#006AA7", "#FECC00"),
    NO: NORDIC("#BA0C2F", "#FFFFFF") + '<rect x="7.3" width="1.6" height="16" fill="#00205B"/><rect y="7.2" width="24" height="1.6" fill="#00205B"/>',
    DK: NORDIC("#C60C30", "#FFFFFF"),
    IS: NORDIC("#02529C", "#FFFFFF") + '<rect x="7.3" width="1.6" height="16" fill="#DC1E35"/><rect y="7.2" width="24" height="1.6" fill="#DC1E35"/>',
    ZA: '<rect width="24" height="16" fill="#001489"/><rect width="24" height="8" fill="#E03C31"/><polygon points="0,0 11,8 0,16" fill="#007749"/><polygon points="0,3 6.5,8 0,13" fill="#000"/>',
    PL: H2("#FFFFFF", "#DC143C"),
    CZ: '<rect width="24" height="8" fill="#FFFFFF"/><rect y="8" width="24" height="8" fill="#D7141A"/><polygon points="0,0 11,8 0,16" fill="#11457E"/>',
    SK: H3("#FFFFFF", "#0B4EA2", "#EE1C25") + '<rect x="5" y="5" width="4" height="5.5" rx="1.5" fill="#EE1C25"/>',
    BG: H3("#FFFFFF", "#00966E", "#D62612"),
    RS: H3("#C6363C", "#0C4076", "#FFFFFF"),
    HR: H3("#FF0000", "#FFFFFF", "#171796") + '<rect x="10" y="5" width="4" height="5" fill="#FF0000"/>',
    BA: '<rect width="24" height="16" fill="#002395"/><polygon points="6,0 18,0 18,16" fill="#FECB00"/>',
    SI: H3("#FFFFFF", "#005DA4", "#ED1C24") + '<circle cx="6.5" cy="5.2" r="1.5" fill="#005DA4"/>',
    MK: '<rect width="24" height="16" fill="#D20000"/><circle cx="12" cy="8" r="2.8" fill="#FFE600"/>',
    HU: H3("#CD2A3E", "#FFFFFF", "#436F4D"),
    FI: NORDIC("#FFFFFF", "#003580"),
    EE: H3("#0072CE", "#000000", "#FFFFFF"),
    RO: V3("#002B7F", "#FCD116", "#CE1126"),
    AL: '<rect width="24" height="16" fill="#E41E20"/><circle cx="12" cy="8" r="3" fill="#111"/>',
    GR: '<rect width="24" height="16" fill="#0D5EAF"/><rect y="2" width="24" height="1.8" fill="#FFF"/><rect y="5.6" width="24" height="1.8" fill="#FFF"/><rect y="9.2" width="24" height="1.8" fill="#FFF"/><rect y="12.8" width="24" height="1.8" fill="#FFF"/><rect width="9" height="9" fill="#0D5EAF"/><rect x="3.7" width="1.6" height="9" fill="#FFF"/><rect y="3.7" width="9" height="1.6" fill="#FFF"/>',
    IL: '<rect width="24" height="16" fill="#FFF"/><rect y="2" width="24" height="2" fill="#0038B8"/><rect y="12" width="24" height="2" fill="#0038B8"/><polygon points="12,5 14.5,9.5 9.5,9.5" fill="none" stroke="#0038B8" stroke-width="0.9"/><polygon points="12,11 14.5,6.5 9.5,6.5" fill="none" stroke="#0038B8" stroke-width="0.9"/>',
    GE: '<rect width="24" height="16" fill="#FFF"/><rect x="10.2" width="3.6" height="16" fill="#FF0000"/><rect y="6.2" width="24" height="3.6" fill="#FF0000"/>',
    AM: H3("#D90012", "#0033A0", "#F2A800"),
    KZ: '<rect width="24" height="16" fill="#00AFCA"/><circle cx="12" cy="8" r="2.7" fill="#FEC50C"/>',
    KG: '<rect width="24" height="16" fill="#E8112D"/><circle cx="12" cy="8" r="3" fill="#FFEF00"/>',
    UZ: '<rect width="24" height="5.2" fill="#0099B5"/><rect y="5.4" width="24" height="5.2" fill="#FFFFFF"/><rect y="10.8" width="24" height="5.2" fill="#1EB53A"/>',
    TJ: '<rect width="24" height="4.8" fill="#CC0000"/><rect y="4.8" width="24" height="6.4" fill="#FFFFFF"/><rect y="11.2" width="24" height="4.8" fill="#006600"/><circle cx="12" cy="8" r="1.4" fill="#F8C300"/>',
    TM: '<rect width="24" height="16" fill="#00843D"/><rect x="3" width="3.5" height="16" fill="#A61C30"/>',
    MN: V3("#DA2032", "#0066B3", "#DA2032"),
    BY: '<rect width="24" height="10.5" fill="#C8313E"/><rect y="10.5" width="24" height="5.5" fill="#4AA657"/><rect width="3.5" height="16" fill="#FFF"/>',
    LT: H3("#FDB913", "#006A44", "#C1272D"),
    LV: '<rect width="24" height="6.4" fill="#9E3039"/><rect y="6.4" width="24" height="3.2" fill="#FFF"/><rect y="9.6" width="24" height="6.4" fill="#9E3039"/>',
    ET: H3("#078930", "#FCDD09", "#DA121A") + '<circle cx="12" cy="8" r="2.6" fill="#0F47AF"/>',
  };

  window.renderFlagSvg = function (code, size = "sm") {
    const cc = String(code || "US").toUpperCase();
    const body = FLAGS[cc] || H2("#475569", "#94a3b8");
    const w = size === "xs" ? 18 : 20;
    const h = size === "xs" ? 12 : 14;
    return `<svg class="flag-svg" width="${w}" height="${h}" viewBox="0 0 24 16" aria-hidden="true">${body}<rect x="0.35" y="0.35" width="23.3" height="15.3" rx="2.4" fill="none" stroke="rgba(148,163,184,0.38)" stroke-width="0.7"/></svg>`;
  };

  window.renderModelFlags = function (codes) {
    const list = Array.isArray(codes) && codes.length ? codes : ["US"];
    const shown = list.slice(0, 3).map((c) => window.renderFlagSvg(c, "xs")).join("");
    const extra = list.length > 3 ? `<span class="flag-more">+${list.length - 3}</span>` : "";
    return `<span class="flag-pack">${shown}${extra}</span>`;
  };
})();
