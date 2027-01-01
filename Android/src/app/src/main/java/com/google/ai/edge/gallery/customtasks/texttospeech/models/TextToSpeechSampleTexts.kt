/*
 * Copyright 2026 Google LLC
 *
 * Licensed under the Apache License, Version 2.0 (the "License");
 * you may not use this file except in compliance with the License.
 * You may obtain a copy of the License at
 *
 *     http://www.apache.org/licenses/LICENSE-2.0
 *
 * Unless required by applicable law or agreed to in writing, software
 * distributed under the License is distributed on an "AS IS" BASIS,
 * WITHOUT WARRANTIES OR CONDITIONS OF ANY KIND, either express or implied.
 * See the License for the specific language governing permissions and
 * limitations under the License.
 */

package com.google.ai.edge.gallery.customtasks.texttospeech.models

import java.util.Locale
import kotlin.random.Random

/**
 * Curated collection of 10 classic Text-to-Speech showcase prompts (15 to 50 words each) across
 * every supported language so users can preview voices effortlessly with "Insert a random sample"
 * or by clicking "Generate speech" directly on an empty input field.
 */
object TextToSpeechSampleTexts {

  val samplesByLanguageSubtag: Map<String, List<String>> =
    mapOf(
      "en" to
        listOf(
          "Welcome to Google AI Edge Gallery. Everything you hear is synthesized completely offline on your device, letting you preview lifelike narration, adjust speed smoothly, and save WAV audio anywhere.",
          "At golden hour along the northern coast, the old lighthouse beam swept calmly across silver waves while fishing boats returned to harbor beneath a sky glowing with amber and violet clouds.",
          "Today's forecast calls for clear morning sunshine near twenty-two degrees, a gentle west breeze by noon, and scattered evening showers that should leave crisp, refreshing air overnight.",
          "Attention passengers on Express Train 408: boarding begins at Platform 12 at 7:45 AM. Please keep your ticket ready and step clear of the yellow safety line before departure.",
          "Warm sourdough bread tastes extraordinary when brushed lightly with olive oil, roasted garlic, sea salt, and fresh rosemary leaves pulled straight from a sunny kitchen garden before dinner.",
          "Hundreds of light-years beyond our solar system, space telescopes capture faint starlight filtering through distant planetary atmospheres, revealing chemical clues about oceans, clouds, and weather on alien worlds.",
          "Good morning! Did you remember to bring an umbrella for the walk downtown, or should we stop by the corner cafe first and wait until the sudden spring drizzle passes?",
          "Take a slow, steady breath in through your nose for four calm counts, pause gently for a moment, and let every hurried thought drift away as your shoulders completely relax.",
          "The quick brown fox dashed past five sleepy owls, carrying crisp brass keys, vibrant velvet ribbons, and gleaming bronze bells down a quiet cobble path before sunrise.",
          "When voice technology respects your privacy and runs directly in your pocket, creative stories, language practice, and everyday accessibility tools remain fast, dependable, and truly yours wherever you travel.",
        ),
      "de" to
        listOf(
          "Willkommen in der Google AI Edge Gallery. Jede Stimme wird vollständig offline direkt auf deinem Smartphone erzeugt, sodass du Texte vorlesen, das Tempo stufenlos anpassen und Audiodateien sichern kannst.",
          "Zur Abenddämmerung an der Nordseeküste zog der alte Leuchtturm ruhig seine Lichtbahnen über silberne Wellen, während kleine Fischerboote sicher in den beleuchteten Hafen unter violetten Wolken zurückkehrten.",
          "Der Wetterbericht für heute verspricht klaren Sonnenschein am Vormittag bei angenehmen einundzwanzig Grad, eine frische Brise aus Westen sowie leichte Regenschauer am späten Abend über dem gesamten Tal.",
          "Achtung am Gleis zwölf: Der Intercity-Express vierhundertacht nach München fährt heute planmäßig um sieben Uhr fünfundvierzig ab. Bitte halten Sie Ihre Fahrkarte bereit und treten Sie hinter die weiße Linie.",
          "Frisch gebackenes Sauerteigbrot duftet besonders köstlich, wenn man die knusprige Kruste mit etwas kaltgepresstem Olivenöl, mildem Knoblauch, Meersalz und fein gehackten Rosmarinzweigen direkt aus dem warmen Ofen verfeinert.",
          "Viele Lichtjahre jenseits unseres Sonnensystems fangen moderne Weltraumteleskope schwaches Sternenlicht ein und entschlüsseln daraus faszinierende Hinweise auf ferne Wolken, tiefe Ozeane und stürmische Atmosphären fremder Planeten.",
          "Guten Morgen! Hast du heute an deinen Regenschirm für den Spaziergang durch die Altstadt gedacht, oder wollen wir zuerst einen warmen Kaffee trinken und den kurzen Frühlingsregen abwarten?",
          "Atme nun ruhig vier Sekunden lang tief durch die Nase ein, halte den Atem einen kurzen Augenblick sanft an und lasse beim langsamen Ausatmen jede Anspannung in deinen Schultern los.",
          "Zwölf flinke Dachse pflückten frühmorgens frische Pfifferlinge zwischen moosigen Fichten, während glitzernde Tautropfen im klaren Licht auf bunten Blättern tanzten und leise Bäche durch das ruhige Tal rauschten.",
          "Wenn moderne Sprachtechnologie zuverlässig offline arbeitet und deine Privatsphäre schützt, bleiben Geschichten, Lernhilfen und kreative Audioprojekte jederzeit schnell erreichbar, ganz ohne Internetverbindung oder Wartezeit unterwegs.",
        ),
      "fr" to
        listOf(
          "Bienvenue dans Google AI Edge Gallery. Chaque voix est synthétisée entièrement hors ligne sur votre appareil pour écouter vos textes, régler la vitesse librement et exporter vos fichiers audio partout.",
          "Au crépuscule le long de la côte bretonne, le vieux phare balayait doucement les vagues argentées tandis que les bateaux de pêche rentraient paisiblement au port sous un ciel doré et violet.",
          "Les prévisions d'aujourd'hui annoncent un matin ensoleillé autour de vingt-deux degrés, une brise légère venue de l'ouest en milieu de journée, puis quelques averses rafraîchissantes en toute fin de soirée.",
          "Attention aux voyageurs du train rapide numéro quatre cent huit : l'embarquement commence sur le quai douze à sept heures quarante-cinq précises. Veuillez préparer votre billet avant la fermeture des portes.",
          "Un pain au levain encore tiède révèle tous ses arômes lorsqu'on le sert avec une huile d'olive parfumée, de l'ail confit, une pincée de fleur de sel et quelques brins de romarin frais.",
          "À des centaines d'années-lumière de notre système solaire, les télescopes spatiaux analysent la lumière filtrée par des atmosphères lointaines afin de révéler des indices précieux sur des océans et nuages inconnus.",
          "Bonjour ! As-tu pensé à prendre un parapluie pour notre promenade dans le vieux quartier, ou préfères-tu savourer un chocolat chaud au café du coin pendant que passe cette averse printanière ?",
          "Prenez une lente inspiration par le nez en comptant calmement jusqu'à quatre, marquez une douce pause silencieuse, puis expirez profondément en laissant vos épaules et votre esprit s'apaiser complètement.",
          "Cinq renards vifs et joyeux traversèrent rapidement le vieux pont couvert de mousse avant l'aube, observant les cloches de bronze briller sous la brume légère d'une fraîche matinée d'automne.",
          "Lorsque la synthèse vocale respecte votre vie privée et fonctionne directement dans votre poche, la lecture, l'apprentissage des langues et la création sonore restent rapides, fluides et accessibles à tout instant.",
        ),
      "es" to
        listOf(
          "Te damos la bienvenida a Google AI Edge Gallery. Toda la voz se genera sin conexión en tu dispositivo para escuchar textos claros, ajustar la velocidad al instante y guardar archivos WAV.",
          "Al caer la tarde sobre la costa norte, la luz del antiguo faro recorría con calma las olas plateadas mientras los barcos pesqueros regresaban al puerto bajo nubes doradas y violetas.",
          "El pronóstico de hoy anuncia una mañana despejada cerca de veintidós grados, una brisa suave del oeste al mediodía y lluvias ligeras por la noche que dejarán un aire fresco y limpio.",
          "Atención pasajeros del tren rápido cuatrocientos ocho: el embarque comienza en el andén doce a las siete cuarenta y cinco de la mañana. Tengan su boleto listo antes de la salida.",
          "El pan artesanal recién horneado sabe maravilloso cuando se acompaña con aceite de oliva virgen, ajo suavemente asado, sal marina en escamas y hojas frescas de romero cortadas del jardín.",
          "A cientos de años luz de nuestro sistema solar, los telescopios espaciales capturan tenue luz estelar que atraviesa atmósferas lejanas, revelando señales claras de nubes, vientos y océanos en otros mundos.",
          "¡Buenos días! ¿Recordaste traer un paraguas para caminar por el centro histórico, o prefieres que entremos primero a la cafetería de la esquina mientras pasa esta lluvia de primavera?",
          "Inhala despacio por la nariz contando con calma hasta cuatro, mantén el aire un breve segundo en silencio y exhala suavemente dejando que tus hombros descansen por completo ahora mismo.",
          "Cinco zorros ágiles cruzaron el puente antiguo bajo una lluvia fina, llevando llaves doradas y cintas brillantes mientras las campanas de bronce sonaban claras en la plaza tranquila del amanecer.",
          "Cuando la tecnología de voz funciona sin internet y protege tu privacidad diaria, narrar historias, practicar nuevos idiomas y crear contenido accesible se vuelve rápido, natural y completamente tuyo.",
        ),
      "fr-ca" to
        listOf(
          "Bienvenue dans Google AI Edge Gallery. Chaque voix est synthétisée entièrement hors ligne sur votre appareil pour écouter vos textes, régler la vitesse librement et exporter vos fichiers audio partout.",
          "Au crépuscule le long du fleuve Saint-Laurent, le vieux phare balayait doucement les vagues argentées tandis que les bateaux rentraient paisiblement au port sous un ciel doré et violet.",
          "Les prévisions d'aujourd'hui annoncent un matin ensoleillé autour de vingt-deux degrés, une brise légère venue de l'ouest en milieu de journée, puis quelques averses rafraîchissantes en fin de soirée.",
          "Attention aux voyageurs du train rapide numéro quatre cent huit : l'embarquement commence sur le quai douze à sept heures quarante-cinq. Veuillez préparer votre billet avant le départ.",
          "Un pain au levain encore tiède révèle tous ses arômes lorsqu'on le sert avec une huile d'olive parfumée, de l'ail rôti, un peu de fleur de sel et du romarin frais.",
          "À des centaines d'années-lumière de notre système solaire, les télescopes spatiaux analysent la lumière filtrée par des atmosphères lointaines afin de révéler des indices sur des océans et nuages inconnus.",
          "Bonjour ! As-tu pensé à prendre un parapluie pour notre marche au centre-ville, ou préfères-tu savourer un café chaud au bistro du coin pendant que passe cette averse ?",
          "Prenez une lente inspiration par le nez en comptant jusqu'à quatre, marquez une douce pause silencieuse, puis expirez profondément en laissant vos épaules s'apaiser complètement.",
          "Cinq renards vifs et joyeux traversèrent le vieux pont couvert de mousse avant l'aube, observant les cloches de bronze briller sous la brume légère d'une fraîche matinée d'automne.",
          "Lorsque la synthèse vocale respecte votre vie privée et fonctionne directement dans votre poche, la lecture, l'apprentissage des langues et la création sonore restent rapides et accessibles à tout instant.",
        ),
      "it" to
        listOf(
          "Ti diamo il benvenuto in Google AI Edge Gallery. Ogni voce nasce completamente offline sul tuo telefono per ascoltare qualsiasi testo, regolare la velocità con precisione e salvare file WAV.",
          "All'ora del tramonto lungo la costa rocciosa, l'antico faro illuminava lentamente le onde d'argento mentre le barche dei pescatori tornavano sicure in porto sotto un cielo pieno di riflessi dorati.",
          "Le previsioni di oggi indicano cielo sereno al mattino intorno a ventidue gradi, una brezza leggera da ovest nel pomeriggio e brevi piogge serali capaci di rinfrescare tutta la città.",
          "Attenzione ai viaggiatori del treno espresso quattrocento otto: l'imbarco apre al binario dodici alle sette e quarantacinque del mattino. Tenete il biglietto pronto prima della chiusura delle porte.",
          "Il pane casereccio appena sfornato sprigiona un profumo irresistibile se condito con olio extravergine d'oliva, aglio dolce arrostito, un pizzico di sale marino e foglie fresche di rosmarino.",
          "A centinaia di anni luce dal nostro sistema solare, i telescopi nello spazio raccolgono deboli raggi di stelle per scoprire nuvole, venti e tracce di oceani su pianeti lontanissimi.",
          "Buongiorno! Hai ricordato di prendere l'ombrello per la nostra passeggiata in centro, oppure preferisci fermarti un attimo al bar all'angolo finché non smette questa pioggia improvvisa di primavera?",
          "Inspira lentamente dal naso contando con calma fino a quattro, trattieni il respiro per un solo istante sereno ed espira dolcemente lasciando scivolare via ogni tensione dalle spalle.",
          "Cinque volpi agili attraversarono di corsa il vecchio ponte di pietra prima dell'alba, seguendo il suono chiaro delle campane di bronzo nella fresca brezza profumata di pini.",
          "Quando la sintesi vocale funziona senza rete e protegge davvero la tua privacy, leggere articoli, studiare lingue straniere e creare audiolibri rimane veloce, fluido e sempre a portata di mano.",
        ),
      "pt" to
        listOf(
          "Boas-vindas à Google AI Edge Gallery. Toda a fala é gerada totalmente offline no seu aparelho, permitindo ouvir textos naturais, ajustar a velocidade livremente e salvar áudios WAV.",
          "Ao entardecer na costa norte, a luz do antigo farol girava suavemente sobre as ondas prateadas enquanto os barcos voltavam ao porto tranquilo sob nuvens douradas e violetas.",
          "A previsão para hoje indica sol forte pela manhã perto de vinte e dois graus, brisa leve de oeste à tarde e pancadas rápidas de chuva que refrescam a noite.",
          "Atenção passageiros do trem expresso quatrocentos e oito: o embarque começa na plataforma doze às sete e quarenta e cinco da manhã. Mantenha seu bilhete em mãos até a partida.",
          "Pão artesanal ainda morno fica delicioso quando servido com azeite extravirgem perfumado, alho assado lentamente, flocos suaves de sal marinho e ramos frescos de alecrim colhidos antes do jantar.",
          "A centenas de anos-luz do nosso sistema solar, telescópios espaciais observam luz estelar filtrada por atmosferas distantes e revelam pistas sobre nuvens, tempestades e oceanos em outros mundos.",
          "Bom dia! Você lembrou de trazer um guarda-chuva para caminharmos pelo centro antigo, ou prefere parar antes na padaria da esquina enquanto essa chuva rápida de primavera passa?",
          "Inspire devagar pelo nariz contando calmamente até quatro, faça uma pausa serena de dois segundos e solte o ar suavemente deixando seus ombros relaxarem por completo agora.",
          "Cinco raposas ágeis cruzaram a ponte antiga sob neblina leve antes do amanhecer, carregando chaves douradas enquanto sinos de bronze tocavam com clareza na praça calma da vila.",
          "Quando a tecnologia de voz respeita sua privacidade e roda direto no bolso, narrar histórias, praticar idiomas e criar áudios acessíveis continua rápido, seguro e disponível onde você estiver.",
        ),
      "nl" to
        listOf(
          "Welkom bij Google AI Edge Gallery. Alle spraak wordt volledig offline op je telefoon aangemaakt, zodat je teksten kunt beluisteren, het tempo soepel aanpast en audiobestanden bewaart.",
          "Tijdens de gouden avondschemering langs de noordkust streek de oude vuurtoren rustig over de zilveren golven terwijl vissersboten veilig de haven binnenvoeren onder warm gekleurde wolken.",
          "Het weerbericht voor vandaag belooft zonnige ochtenduren rond tweeëntwintig graden, een zachte westenwind rond het middaguur en korte avondbuien die zorgen voor frisse lucht in de nacht.",
          "Attentie reizigers voor sneltrein vierhonderdacht: het instappen begint op spoor twaalf om kwart voor acht in de ochtend. Houd uw vervoerbewijs gereed en blijf achter de gele veiligheidsstreep.",
          "Warm zuurdesembrood smaakt verrukkelijk met een scheutje geurige olijfolie, zacht geroosterde knoflook, een snufje zeezout en verse takjes rozemarijn rechtstreeks uit de zonnige kruidentuin.",
          "Honderden lichtjaren buiten ons zonnestelsel vangen ruimtetelescopen zwak sterlicht op door verre atmosferen heen en ontdekken zo boeiende aanwijzingen voor wolken, winden en diepe oceanen op andere planeten.",
          "Goedemorgen! Heb je eraan gedacht een paraplu mee te nemen voor onze wandeling door de stad, of zullen we eerst warme thee drinken tot deze voorjaarsbui voorbij is?",
          "Adem rustig vier tellen in door je neus, houd een kort en stil moment vast tussen twee gedachten, en adem langzaam uit terwijl je schouders helemaal ontspannen zakken.",
          "Vijf vlugge vossen sprongen bij zonsopgang geruisloos over de houten brug, terwijl bronzen klokken helder luidden boven het stille marktplein tussen bloeiende lindebomen en oude gevels.",
          "Wanneer spraaktechnologie je privacy beschermt en direct lokaal op je apparaat draait, blijven verhalen, taaloefeningen en toegankelijke hulpmiddelen altijd razendsnel en betrouwbaar onderweg beschikbaar.",
        ),
      "ja" to
        listOf(
          "グーグルエーアイエッジギャラリーへようこそ。音声はすべて端末内で完全にオフライン合成され、自然な朗読の確認や再生速度の調整、音声ファイルの保存や共有までいつでも快適に行えます。",
          "夕暮れの北の海辺では、古い灯台の光が銀色の波の上を静かに照らし、琥珀色と紫色の雲が広がる空の下で、漁船が穏やかな港へとゆっくり戻ってきました。",
          "今日の天気予報によると、午前中は二十二度前後で心地よく晴れわたり、昼ごろから穏やかな西風が吹き、夜には短い通り雨が降って澄んだ涼しい空気に包まれる見込みです。",
          "特急列車四百八号にご乗車のお客様にお知らせいたします。午前七時四十五分発の列車は、十二番ホームから発車いたしますので、切符をご準備のうえ黄色い線の内側でお待ちください。",
          "焼きたての温かいカンパーニュに、香り高いオリーブオイルとじっくり焼いたニンニク、海塩、そして庭から摘んだばかりの新鮮なローズマリーを添えると、夕食前のひとときが格別になります。",
          "太陽系から何百光年も離れた宇宙では、最新の宇宙望遠鏡が遠くの恒星の光を観測し、未知の惑星の雲や嵐、豊かな海の存在を示す手がかりを次々と見つけ出しています。",
          "おはようございます。これから旧市街を散歩するのに傘は持ってきていますか。それとも急な春の雨が通り過ぎるまで、角の喫茶店で温かい飲み物でも飲みながら少し待ちましょうか。",
          "鼻からゆっくり四つ数えながら息を吸い込み、ほんの一瞬だけ静かに息を止めてから、急いでいた思考を手放すように肩の力を抜いて長く穏やかに息を吐き出しましょう。",
          "夜明け前の静かな石畳の小道を、鮮やかな鈴と真鍮の鍵を携えた五匹の機敏なキツネが駆け抜け、木々の朝露が柔らかな光を受けてきらきらと美しく輝いていました。",
          "プライバシーを守りながら手元で素早く動く音声技術があれば、物語の朗読も外国語の練習も日々のアクセシビリティ支援も、いつでもどこでも安心して自由に楽しめます。",
        ),
      "zh" to
        listOf(
          "欢迎来到谷歌离线人工智能画廊。所有语音都会在你的手机本地离线合成，不仅能自由调节语速和逐词跟踪，还能随时导出高清音频文件分享给朋友。",
          "黄昏时分的北方海岸，古老灯塔柔和的光束缓缓掠过银色海面，金色与紫罗兰色的晚霞映照着港湾，满载而归的渔船正沿着平静水波靠岸。",
          "今天天气晴朗舒适，上午气温大约二十二度，微风从西边轻轻吹来，傍晚可能会有短暂小雨，雨后的夜晚空气将会格外清新凉爽，适合出门散步。",
          "乘坐四百零八次快速列车的旅客请注意，本次列车将在早上七点四十五分于十二号站台准时发车，请提前准备好车票，并站在黄色安全线以内有序候车。",
          "刚出炉的热腾腾酸面包外脆内软，刷上少许清香橄榄油，搭配慢烤蒜瓣、天然海盐和院子里刚摘的新鲜迷迭香，整间厨房都弥漫着温暖诱人的香气。",
          "在距离太阳系数百光年之外的深空中，空间望远镜捕捉到穿过遥远行星大气的微弱星光，从而揭示出那些陌生世界可能拥有厚重云层与广阔海洋的线索。",
          "早上好！你记得为今天下午的古城漫步带把雨伞吗？如果外面还在飘着阵雨，不如我们先去街角那家温暖的咖啡馆坐一会儿，等天气放晴再出发。",
          "请闭上眼睛，用鼻子缓慢地吸气并在心里默数四秒，轻轻停顿片刻感受当下的宁静，然后再缓缓呼气，让双肩和疲惫的思绪在舒展中彻底放松下来。",
          "清晨薄雾还未散尽时，五只灵巧的小狐狸穿过古老石桥奔向林间小径，清脆的铜铃声随风回荡在露水未干的松林与宁静村庄之间。",
          "当语音合成技术尊重你的个人隐私并在口袋里离线运行时，无论是聆听长篇故事、练习各国语言发音，还是日常无障碍阅读，都能保持迅速可靠与自在从容。",
        ),
      "yue" to
        listOf(
          "歡迎嚟到離線人工智能語音畫廊。所有語音都會喺你部手機本地即時離線合成，你可以自由調較播放速度、逐字跟讀，仲可以隨時將錄音檔案儲存同分享俾朋友。",
          "黃昏時分喺北方海岸邊，古老燈塔嘅柔和燈光慢慢掃過銀白色海面，金色同紫羅蘭色嘅晚霞映紅咗整個海灣，漁船正沿住平靜海浪慢慢駛返港口。",
          "今日天氣晴朗又舒服，朝早氣溫大約廿二度，中午會吹嚟一陣清涼西風，傍晚可能會落一場短暫陣雨，落完雨之後夜晚空氣會變得特別清新爽朗。",
          "各位準備搭四百零八號特快列車嘅乘客請留意，列車將會喺朝早七點四十五分由十二號月台準時開出，請預先準備好車票並企喺黃色安全線後面等上車。",
          "新鮮出爐嘅酸種麵包外脆內軟，搽少少清香橄欖油，再配埋慢烤蒜頭、天然海鹽同陽台啱啱摘落嚟嘅迷迭香，成間屋都即時充滿溫暖迷人嘅烘焙香氣。",
          "喺距離太陽系幾百光年以外嘅深空入面，太空望遠鏡捕捉到穿過遙遠行星大氣層嘅微弱星光，幫我哋發現嗰啲陌生星球可能存在雲層同埋浩瀚海洋嘅線索。",
          "早晨呀！你今日出街行舊城區有冇記得帶遮呀？如果出面仲落緊毛毛細雨，不如我哋先去街角間咖啡室坐低飲杯熱飲，等停雨先再繼續行啦。",
          "請慢慢用鼻吸氣並喺心入面數四秒，輕輕停一停感受周圍安靜嘅氣氛，跟住再慢慢呼出嚟，等膊頭同埋所有緊張嘅念頭都跟住完全放鬆落嚟。",
          "天光前薄霧仲未散開，五隻醒目嘅小狐狸輕快咁跑過古老石橋，清脆嘅銅鈴聲喺沾滿露水嘅松樹林同寧靜村莊之間迴盪，迎接全新嘅一日。",
          "當語音技術尊重個人私隱並直接喺手機離線運作，無論係聽故事、練習唔同國家嘅語言發音，定係日常閱讀輔助，都可以保持流暢、可靠同真正屬於你自己。",
        ),
      "ko" to
        listOf(
          "구글 AI 엣지 갤러리에 오신 것을 환영합니다. 모든 음성은 기기 내부에서 완전히 오프라인으로 생성되므로 자연스러운 낭독을 듣고 재생 속도를 세밀하게 조절하며 파일로 저장할 수 있습니다.",
          "해 질 녘 북쪽 바닷가에서는 오래된 등대의 불빛이 은빛 파도 위를 잔잔히 비추었고, 호박색과 보라색 구름 아래로 고기잡이배들이 평온한 항구로 돌아오고 있었습니다.",
          "오늘 일기 예보에 따르면 오전 기온은 영상 이십이도로 맑고 포근하며, 낮에는 시원한 서풍이 불다가 밤늦게 가벼운 비가 내려 공기가 한층 상쾌해질 전망입니다.",
          "사백팔번 급행열차를 이용하실 승객 여러분께 안내드립니다. 오전 일곱 시 사십오분 출발 열차는 십이번 승강장에서 탑승하오니 승차권을 준비하시고 안전선 뒤에서 기다려 주시기 바랍니다.",
          "갓 구워 따끈한 사워도우 빵에 향긋한 올리브 오일과 은은하게 구운 마늘, 바다 소금, 그리고 햇살 가득한 텃밭에서 딴 신선한 로즈마리를 곁들이면 저녁 식사가 특별해집니다.",
          "태양계에서 수백 광년 떨어진 우주 공간에서는 첨단 우주망원경이 먼 행성의 대기를 스쳐 온 희미한 별빛을 분석해 외계 바다와 구름의 흔적을 밝혀내고 있습니다.",
          "좋은 아침이에요! 오늘 시내를 산책할 때 쓸 우산은 챙기셨나요? 혹시 갑자기 봄비가 내린다면 모퉁이 카페에 잠시 들러 따뜻한 차를 마시며 비가 그치기를 기다려 보아요.",
          "코로 천천히 네 박자 동안 숨을 들이마시고 잠시 고요하게 멈춘 뒤, 바쁜 생각들을 모두 내려놓는 마음으로 어깨의 긴장을 풀며 길게 내쉬어 보세요.",
          "이른 새벽 맑은 이슬이 내린 돌길을 따라 날랜 여우 다섯 마리가 청동 방울과 열쇠를 울리며 지나갔고, 고요한 숲속에는 시원한 아침 바람이 감돌았습니다.",
          "개인정보를 안전하게 지키며 주머니 속에서 바로 작동하는 음성 기술 덕분에 이야기 낭독과 외국어 회화 연습, 일상 속 접근성 도구가 언제 어디서나 빠르고 든든하게 함께합니다.",
        ),
      "hi" to
        listOf(
          "गूगल एआई एज गैलरी में आपका स्वागत है। यहाँ हर आवाज़ पूरी तरह ऑफ़लाइन आपके फ़ोन पर ही तैयार होती है, जिससे आप स्पष्ट उच्चारण सुन सकते हैं, गति बदल सकते हैं और ऑडियो सहेज सकते हैं।",
          "सूरज ढलते समय उत्तरी समुद्र तट पर पुराने प्रकाशस्तंभ की रोशनी चाँदी जैसी लहरों पर घूम रही थी, और सुनहरे व बैंगनी बादलों के नीचे मछुआरों की नावें शांत बंदरगाह लौट रही थीं।",
          "आज के मौसम विभाग के अनुसार सुबह तापमान बाईस डिग्री के आसपास सुहावना और धूप वाला रहेगा, दोपहर में हल्की पश्चिमी हवा चलेगी और रात में हल्की बारिश से हवा ताज़ी हो जाएगी।",
          "एक्सप्रेस ट्रेन संख्या चार सौ आठ के यात्रियों कृपया ध्यान दें: प्लेटफ़ॉर्म बारह से सुबह सात बजकर पैंतालीस मिनट पर प्रस्थान शुरू होगा। कृपया अपना टिकट तैयार रखें और सुरक्षा रेखा से पीछे रहें।",
          "ताज़ी पकी गरम ब्रेड पर खुशबूदार जैतून का तेल, भुना हुआ लहसुन, समुद्री नमक और बगीचे से तोड़ी गई ताज़ा रोज़मेरी की पत्तियाँ लगाने से शाम का नाश्ता बेहद स्वादिष्ट बन जाता है।",
          "हमारे सौरमंडल से सैकड़ों प्रकाश-वर्ष दूर, अंतरिक्ष दूरबीनें दूरस्थ ग्रहों के वातावरण से छनकर आती हल्की रोशनी को पकड़ती हैं और वहाँ के बादलों व महासागरों के रोचक संकेत खोजती हैं।",
          "सुप्रभात! क्या आपने आज पुराने शहर की सैर के लिए छाता साथ रखा है, या फिर हल्की फुहार रुकने तक हम कोने वाले कैफ़े में बैठकर एक कप गरमा-गरम चाय का आनंद लें?",
          "नाक से धीरे-धीरे चार तक गिनते हुए गहरी साँस अंदर लें, एक शांत पल के लिए रुकें, और फिर धीरे-धीरे साँस छोड़ते हुए अपने कंधों का सारा तनाव पूरी तरह हल्का होने दें।",
          "भोर होने से पहले ओस से भीगी शांत पगडंडी पर पाँच फुर्तीली लोमड़ियाँ पीतल की चाबियाँ और चमकती घंटियाँ लेकर दौड़ीं, जबकि दूर पेड़ों के बीच ठंडी सुबह की हवा गूँज रही थी।",
          "जब आधुनिक आवाज़ तकनीक आपकी गोपनीयता का सम्मान करते हुए सीधे आपकी जेब में काम करती है, तब कहानियाँ सुनना, नई भाषाएँ सीखना और रोज़मर्रा की सुविधा पाना हर जगह आसान रहता है।",
        ),
      "ar" to
        listOf(
          "مرحباً بكم في معرض الذكاء الاصطناعي المحلي من غوغل. يتم توليد كل صوت بالكامل دون اتصال على جهازك، مما يتيح لك الاستماع بوضوح وتغيير السرعة بسهولة وحفظ المقاطع ومشاركتها.",
          "عند الغروب على الساحل الشمالي، كان ضوء المنارة القديمة يمسح الأمواج الفضية بهدوء بينما كانت قوارب الصيد تعود بأمان إلى الميناء تحت سماء تلمع بالغيوم الذهبية والبنفسجية.",
          "تشير توقعات الطقس اليوم إلى صباح مشمس ومعتدل حول اثنتين وعشرين درجة مئوية، مع نسيم غربي لطيف ظهراً وزخات مطر خفيفة مساءً تترك الهواء نقياً ومنعشاً طوال الليل.",
          "يرجى انتباه المسافرين على القطار السريع رقم أربعمئة وثمانية: يبدأ الصعود من الرصيف رقم اثني عشر في الساعة السابعة وخمس وأربعين دقيقة صباحاً، لذا جهزوا التذاكر قبل موعد المغادرة.",
          "يمنح الخبز الطازج الدافئ مذاقاً رائعاً عندما يُمسح بزيت الزيتون البكر والثوم المشوي ورشة من ملح البحر وأوراق إكليل الجبل الخضراء المقطوفة حديثاً من حديقة المنزل.",
          "على بُعد مئات السنين الضوئية خارج مجموعتنا الشمسية، تلتقط التلسكوبات الفضائية ضوء النجوم الخافت عبر أجواء الكواكب البعيدة لتكشف دلائل علمية مدهشة عن الغيوم والمحيطات في عوالم أخرى.",
          "صباح الخير! هل تذكرت إحضار مظلة لنزهتنا في وسط المدينة اليوم، أم تفضل أن نجلس أولاً في المقهى القريب ونحتسي مشروباً دافئاً حتى يتوقف رذاذ الربيع الخفيف؟",
          "خذ نفساً عميقاً وبطيئاً عبر أنفك بينما تعد بهدوء إلى أربعة، توقف للحظة هادئة قصيرة، ثم أخرج الزفير برفق واترك كل التوتر يتلاشى تماماً من كتفيك الآن.",
          "عبرت خمسة ثعالب رشيقة الجسر الحجري القديم قبل الفجر، حاملةً مفاتيح نحاسية لامعة وأشرطة ملونة بينما كانت أجراس القرية ترن بوضوح في نسيم الصباح الهادئ بين الأشجار.",
          "عندما تحترم تقنيات الصوت خصوصيتك وتعمل مباشرة في جيبك دون إنترنت، تظل رواية القصص وممارسة اللغات الجديدة وأدوات القراءة الميسرة سريعة وموثوقة معك في كل مكان.",
        ),
      "ru" to
        listOf(
          "Добро пожаловать в Google AI Edge Gallery. Вся речь синтезируется полностью автономно на вашем устройстве: слушайте естественное чтение, плавно меняйте скорость и сохраняйте аудиофайлы куда угодно.",
          "На закате вдоль северного побережья луч старого маяка спокойно скользил по серебряным волнам, а рыбацкие лодки возвращались в тихую гавань под золотыми и лиловыми облаками вечернего неба.",
          "По сегодняшнему прогнозу ожидается ясное солнечное утро около двадцати двух градусов, лёгкий западный ветер к полудню и короткие вечерние дожди, которые принесут свежий прохладный воздух.",
          "Внимание пассажирам скорого поезда номер четыреста восемь: посадка на двенадцатой платформе начинается ровно в семь часов сорок пять минут утра. Пожалуйста, держите билеты наготове у входа.",
          "Тёплый домашний хлеб на закваске становится особенно вкусным, если слегка смазать корочку ароматным оливковым маслом, запечённым чесноком, морской солью и свежими веточками душистого розмарина прямо к ужину.",
          "За сотни световых лет от Солнечной системы космические телескопы улавливают слабый свет далёких звёзд сквозь атмосферы экзопланет и находят убедительные следы облаков и глубоких океанов.",
          "Доброе утро! Вы не забыли взять зонт для нашей прогулки по старому центру города, или сначала зайдём в уютное кафе на углу и переждём весенний дождик?",
          "Сделайте медленный глубокий вдох через нос на четыре спокойных счёта, задержитесь на короткое мгновение тишины и плавно выдохните, позволяя плечам полностью расслабиться прямо сейчас.",
          "Перед самым рассветом пять шустрых лисиц пробежали по тихому каменному мосту, пока звонкие бронзовые колокола чисто звучали над утренним туманом среди высоких зелёных елей.",
          "Когда речевые технологии берегут вашу приватность и работают без сети прямо в кармане, чтение книг, изучение языков и повседневные инструменты доступности всегда остаются быстрыми и надёжными.",
        ),
      "th" to
        listOf(
          "ยินดีต้อนรับสู่แกลเลอรีปัญญาประดิษฐ์แบบออฟไลน์จากกูเกิล เสียงพูดทั้งหมดถูกสร้างขึ้นบนเครื่องของคุณโดยตรง ทำให้ฟังเสียงอ่านเป็นธรรมชาติ ปรับความเร็วได้อย่างอิสระ และบันทึกไฟล์เสียงไว้ใช้งานได้ทุกที่",
          "ในช่วงเวลาพลบค่ำริมชายฝั่งทางเหนือ แสงไฟจากประภาคารเก่าแก่สาดส่องข้ามเกลียวคลื่นสีเงินอย่างสงบ ขณะที่เรือประมงค่อย ๆ แล่นกลับเข้าสู่ท่าเรืออันอบอุ่นใต้ท้องฟ้าสีทองและสีม่วงอ่อน",
          "พยากรณ์อากาศวันนี้คาดว่าช่วงเช้าท้องฟ้าแจ่มใสและมีแดดอ่อน ๆ อุณหภูมิประมาณยี่สิบสององศา ช่วงเที่ยงมีลมอ่อนพัดมาจากทิศตะวันตก และช่วงค่ำอาจมีฝนโปรยปรายช่วยให้อากาศเย็นสบาย",
          "ประกาศสำหรับผู้โดยสารรถไฟด่วนพิเศษขบวนที่สี่ร้อยแปด รถไฟจะเปิดให้ขึ้นขบวนที่ชานชาลาสิบสองในเวลาเจ็ดนาฬิกาสี่สิบห้านาที กรุณาเตรียมตั๋วโดยสารให้พร้อมก่อนเวลาออกเดินทาง",
          "ขนมปังซาวโดวจ์อบใหม่ร้อน ๆ จะหอมอร่อยเป็นพิเศษเมื่อทาน้ำมันมะกอกกลิ่นหอม ปรุงด้วยกระเทียมย่าง เกลือทะเล และใบโรสแมรีสดที่เด็ดมาจากสวนหน้าบ้านก่อนมื้อค่ำ",
          "ห่างออกไปหลายร้อยปีแสงนอกระบบสุริยะ กล้องโทรทรรศน์อวกาศสามารถตรวจจับแสงดาวอันริบหรี่ที่ส่องผ่านชั้นบรรยากาศของดาวเคราะห์อันไกลโพ้น เพื่อค้นหาเบาะแสของก้อนเมฆและมหาสมุทรบนโลกใบอื่น",
          "สวัสดีตอนเช้า วันนี้คุณพกร่มติดตัวมาสำหรับเดินเล่นในย่านเมืองเก่าด้วยหรือเปล่า หรือเราควรแวะพักดื่มชาอุ่น ๆ ที่ร้านมุมถนนก่อนเพื่อรอให้ฝนฤดูใบไม้ผลิซาลงสักครู่",
          "ลองสูดลมหายใจเข้าทางจมูกอย่างช้า ๆ นับหนึ่งถึงสี่ในใจ หยุดพักสักครู่ในความเงียบสงบ แล้วค่อย ๆ ผ่อนลมหายใจออกเพื่อให้ไหล่และความคิดที่เร่งรีบได้ผ่อนคลายอย่างเต็มที่",
          "ก่อนรุ่งสางบนทางเดินหินอันเงียบสงบ สุนัขจิ้งจอกแสนปราดเปรียวห้าตัววิ่งผ่านสะพานเก่าไปพร้อมเสียงกระดิ่งทองเหลืองใสกังวาน ท่ามกลางหมอกบางและแสงเช้าที่ส่องผ่านยอดไม้เขียวชอุ่ม",
          "เมื่อเทคโนโลยีเสียงเคารพความเป็นส่วนตัวและทำงานได้โดยไม่ต้องต่ออินเทอร์เน็ต ทั้งการฟังนิทาน การฝึกออกเสียงภาษาต่างประเทศ และเครื่องมือช่วยอ่านในชีวิตประจำวันก็จะรวดเร็วและพร้อมใช้งานเสมอ",
        ),
      "vi" to
        listOf(
          "Chào mừng bạn đến với Google AI Edge Gallery. Mọi giọng nói đều được tổng hợp hoàn toàn ngoại tuyến ngay trên thiết bị, giúp bạn nghe đọc văn bản, chỉnh tốc độ linh hoạt và lưu tệp âm thanh tiện lợi.",
          "Vào khoảnh khắc hoàng hôn dọc bờ biển phía bắc, ánh đèn từ ngọn hải đăng cổ nhẹ nhàng quét qua từng con sóng bạc trong khi những con thuyền đánh cá trở về bến bình yên dưới bầu trời rực tím vàng.",
          "Dự báo thời tiết hôm nay cho biết buổi sáng trời quang đãng mát mẻ khoảng hai mươi hai độ, buổi trưa có gió tây nhẹ và chiều tối có vài cơn mưa rào thoáng qua giúp không khí trong lành suốt đêm.",
          "Xin thông báo tới quý hành khách đi tàu tốc hành số bốn trăm lẻ tám: tàu sẽ bắt đầu đón khách tại sân ga mười hai lúc bảy giờ bốn mươi lăm sáng. Vui lòng chuẩn bị sẵn vé trước giờ khởi hành.",
          "Ổ bánh mì men tự nhiên còn ấm nóng sẽ thật tuyệt vời khi phết nhẹ dầu ô liu thơm ngậy, tỏi nướng dịu ngọt, chút muối biển và vài nhánh hương thảo tươi mới hái ngoài vườn trước bữa tối.",
          "Cách hệ mặt trời hàng trăm năm ánh sáng, kính viễn vọng không gian thu nhận ánh sao mờ ảo xuyên qua khí quyển của các hành tinh xa xôi, hé lộ dấu vết quý giá về mây mù và đại dương ngoài vũ trụ.",
          "Chào buổi sáng! Hôm nay bạn có nhớ mang theo chiếc ô để chúng ta đi dạo quanh khu phố cổ không, hay mình ghé quán cà phê góc đường nghỉ một lát đợi cơn mưa xuân bất chợt này tạnh hẳn?",
          "Hãy hít một hơi thật chậm và sâu bằng mũi trong bốn nhịp đếm êm ái, giữ lại một khoảnh khắc tĩnh lặng ngắn ngủi, rồi thở ra nhẹ nhàng để đôi vai và tâm trí được thư giãn hoàn toàn.",
          "Trước lúc bình minh ló rạng, năm chú cáo nhanh nhẹn chạy qua cây cầu đá cũ phủ rêu xanh, hòa cùng tiếng chuông đồng ngân vang trong làn sương sớm dịu mát giữa khu rừng thông yên ả.",
          "Khi công nghệ giọng nói tôn trọng quyền riêng tư và vận hành ngay trong túi áo bạn, việc đọc truyện, luyện phát âm ngoại ngữ và hỗ trợ tiếp cận mỗi ngày luôn nhanh chóng, tin cậy và hoàn toàn chủ động.",
        ),
      "id" to
        listOf(
          "Selamat datang di Google AI Edge Gallery. Seluruh suara disintesis sepenuhnya secara luring di perangkat Anda sehingga Anda dapat mendengarkan teks, mengatur kecepatan dengan bebas, dan menyimpan rekaman WAV.",
          "Saat senja di pesisir utara, cahaya mercusuar tua menyapu lembut ombak keperakan sementara perahu nelayan kembali dengan tenang ke pelabuhan di bawah langit berawan jingga dan ungu.",
          "Prakiraan cuaca hari ini menunjukkan pagi cerah bersuhu sekitar dua puluh dua derajat, hembusan angin barat lembut di siang hari, serta hujan ringan malam nanti yang menyegarkan udara.",
          "Perhatian bagi penumpang kereta ekspres empat ratus delapan: proses naik kereta dimulai di peron dua belas pukul tujuh lewat empat puluh lima pagi. Harap siapkan tiket Anda sebelum keberangkatan.",
          "Roti sourdough hangat terasa istimewa saat diolesi minyak zaitun wangi, bawang putih panggang lembut, garam laut, serta daun rosemary segar yang baru dipetik dari kebun dapur sebelum makan malam.",
          "Ratusan tahun cahaya di luar tata surya kita, teleskop luar angkasa menangkap cahaya bintang redup melalui atmosfer planet jauh dan menemukan petunjuk berharga mengenai awan serta lautan dunia lain.",
          "Selamat pagi! Apakah kamu ingat membawa payung untuk berjalan santai di pusat kota tua, atau kita singgah sebentar di kafe sudut jalan sambil menunggu gerimis musim hujan ini reda?",
          "Tarik napas pelan melalui hidung selama empat hitungan tenang, tahan sejenak dalam keheningan yang nyaman, lalu hembuskan perlahan sambil membiarkan kedua bahu dan pikiran Anda benar-benar rileks.",
          "Lima rubah lincah berlari melewati jembatan batu tua sebelum matahari terbit, membawa kunci kuningan mengilap sementara lonceng perunggu berbunyi jernih di tengah kabut tipis pagi yang sejuk.",
          "Ketika teknologi suara menghargai privasi dan berjalan langsung di saku Anda, mendengarkan cerita, berlatih bahasa asing, serta alat bantu aksesibilitas harian selalu terasa cepat dan dapat diandalkan.",
        ),
      "ms" to
        listOf(
          "Selamat datang ke Google AI Edge Gallery. Semua pertuturan dijana sepenuhnya secara luar talian pada peranti anda agar anda mudah mendengar teks, melaras kelajuan dengan tepat, dan menyimpan audio WAV.",
          "Ketika senja di pesisir pantai utara, cahaya rumah api lama menyapu ombak perak dengan tenang sementara bot nelayan pulang ke pelabuhan di bawah awan keemasan dan ungu.",
          "Ramalan cuaca hari ini menjanjikan pagi yang cerah sekitar dua puluh dua darjah, tiupan angin barat yang nyaman pada waktu tengah hari, serta hujan ringan pada sebelah malam yang menyegarkan udara.",
          "Perhatian kepada penumpang kereta api ekspres empat ratus lapan: urusan menaiki kereta api bermula di platform dua belas pada pukul tujuh empat puluh lima pagi. Sila sediakan tiket sebelum berlepas.",
          "Roti sourdough suam terasa sungguh enak apabila disapu minyak zaitun harum, bawang putih bakar lembut, garam laut, dan daun rosemary segar yang baru dipetik dari taman dapur sebelum makan malam.",
          "Ratusan tahun cahaya jauh dari sistem suria kita, teleskop angkasa mengesan cahaya bintang malap melalui atmosfera planet jauh lalu mendedahkan petunjuk tentang awan serta lautan di dunia asing.",
          "Selamat pagi! Adakah anda ingat untuk membawa payung bagi berjalan-jalan di bandar lama, atau patutkah kita singgah di kafe sudut jalan dahulu sementara menanti gerimis ringan ini berhenti?",
          "Tarik nafas perlahan melalui hidung sambil mengira empat saat dengan tenang, berhenti seketika dalam suasana damai, kemudian hembuskan nafas lembut dan biarkan bahu anda berehat sepenuhnya sekarang.",
          "Lima ekor musang tangkas melintasi jambatan batu lama sebelum subuh, membawa kunci tembaga berkilauan sementara loceng gangsa berbunyi nyaring dalam kabus nipis pagi yang segar dan damai.",
          "Apabila teknologi suara menghormati privasi dan berjalan terus di dalam poket anda, penceritaan kisah, latihan bahasa baharu, dan alat kebolehcapaian harian sentiasa kekal pantas, selamat, dan boleh diharap.",
        ),
      "tr" to
        listOf(
          "Google AI Edge Gallery uygulamasına hoş geldiniz. Duyduğunuz tüm sesler cihazınızda tamamen çevrimdışı üretilir; metinleri doğal tonda dinleyebilir, hızı hassasça ayarlayabilir ve WAV dosyalarını kaydedebilirsiniz.",
          "Kuzey kıyısında gün batarken eski deniz fenerinin ışığı gümüş dalgaların üzerinden sakince geçti ve balıkçı tekneleri kehribar ile mor bulutların altındaki limana güvenle geri döndü.",
          "Bugünkü hava tahminine göre sabah saatleri yirmi iki derece civarında açık ve güneşli olacak, öğleden sonra hafif batı rüzgarı esecek ve akşam kısa yağmurlar havayı ferahlatacak.",
          "Dört yüz sekiz numaralı ekspres tren yolcularının dikkatine: on ikinci perondan biniş işlemleri sabah saat yedi kırk beşte başlayacaktır. Lütfen biletinizi hazırlayıp sarı çizginin gerisinde bekleyiniz.",
          "Fırından yeni çıkmış ılık ekşi mayalı ekmek; aromatik zeytinyağı, fırınlanmış sarımsak, deniz tuzu ve akşam yemeğinden hemen önce bahçeden toplanmış taze biberiye yapraklarıyla olağanüstü lezzetli olur.",
          "Güneş sistemimizden yüzlerce ışık yılı uzakta, uzay teleskopları uzak gezegenlerin atmosferlerinden süzülen zayıf yıldız ışığını yakalayarak başka dünyalardaki bulutlar ve okyanuslar hakkında değerli ipuçları topluyor.",
          "Günaydın! Eski şehirdeki yürüyüşümüz için yanına şemsiye almayı hatırladın mı, yoksa bu ani bahar yağmuru dinene kadar köşedeki sıcak kafede oturup birer çay mı içelim?",
          "Burnundan yavaşça dörde kadar sayarak derin bir nefes al, sessiz ve huzurlu bir an boyunca bekle, ardından omuzlarını tamamen gevşeterek tüm yorgunluğu usulca dışarı bırak.",
          "Şafaktan önce beş çevik tilki, ellerinde pirinç anahtarlar ve parlayan bronz çanlarla taş köprüyü hızla geçti; sabah çiyinin süslediği sessiz patikada rüzgar tatlı bir melodi gibi esti.",
          "Ses teknolojisi gizliliğinize saygı duyup doğrudan cebinizde internet olmadan çalıştığında, sesli kitap dinlemek, yabancı dil pratiği yapmak ve günlük erişilebilirlik araçları her yolculukta yanınızda kalır.",
        ),
      "pl" to
        listOf(
          "Witamy w Google AI Edge Gallery. Cała mowa powstaje całkowicie offline na Twoim urządzeniu, więc możesz odsłuchiwać dowolny tekst, płynnie zmieniać tempo odtwarzania oraz zapisywać nagrania.",
          "O złotej godzinie nad północnym wybrzeżem światło starej latarni spokojnie omiatało srebrzyste fale, podczas gdy kutry rybackie wracały bezpiecznie do portu pod bursztynowym i fioletowym niebem.",
          "Dzisiejsza prognoza zapowiada pogodny poranek z temperaturą około dwudziestu dwóch stopni, łagodny zachodni wiatr w południe oraz przelotne wieczorne opady, które zostawią świeże i rześkie powietrze.",
          "Uwaga pasażerowie pociągu ekspresowego numer czterysta osiem: wejście na peronie dwunastym rozpoczyna się o godzinie siódmej czterdzieści pięć rano. Prosimy przygotować bilety przed odjazdem.",
          "Ciepły chleb na zakwasie smakuje wyśmienicie z odrobiną oliwy z oliwek, pieczonym czosnkiem, szczyptą soli morskiej oraz świeżymi gałązkami rozmarynu przyniesionymi przed kolacją z ogrodu.",
          "Setki lat świetlnych poza Układem Słonecznym teleskopy kosmiczne rejestrują słabe światło gwiazd przenikające przez odległe atmosfery, odkrywając cenne ślady chmur, wiatrów i głębokich oceanów na innych światach.",
          "Dzień dobry! Czy pamiętałeś, żeby zabrać parasol na spacer po starym mieście, czy może najpierw wstąpimy do kawiarni na rogu i poczekamy, aż ten wiosenny deszcz ustanie?",
          "Weź powolny, spokojny wdech przez nos licząc w myślach do czterech, zatrzymaj się na krótką chwilę ciszy, a następnie wypuść powietrze pozwalając ramionom zupełnie się rozluźnić.",
          "Tuż przed świtem pięć zwinnych lisów przebiegło cicho przez stary kamienny most, gdy mosiężne dzwony rozbrzmiewały czystym tonem nad rosą osiadłą na leśnej ścieżce wśród sosen.",
          "Gdy technologia mowy szanuje Twoją prywatność i działa bezpośrednio w kieszeni bez sieci, słuchanie opowieści, nauka języków i codzienne wsparcie dostępności są zawsze szybkie i niezawodne.",
        ),
      "sv" to
        listOf(
          "Välkommen till Google AI Edge Gallery. Allt tal skapas helt offline direkt på din telefon så att du kan lyssna på text, justera uppspelningshastigheten fritt och spara ljudfiler.",
          "I kvällssolen längs den norra kusten svepte den gamla fyrens ljus stilla över silvriga vågor medan fiskebåtarna återvände tryggt till hamnen under gyllene och violetta moln.",
          "Dagens prognos utlovar klar morgonsol kring tjugotvå grader, en mild västlig bris mitt på dagen och lätta kvällsskurar som lämnar frisk och sval luft över hela staden.",
          "Meddelande till resenärer på expresståg fyrahundraåtta: ombordstigning sker vid spår tolv klockan sju fyrtiofem på morgonen. Ha er biljett redo och stå innanför den gula säkerhetslinjen.",
          "Varmt surdegsbröd smakar fantastiskt med mild olivolja, mjukt rostad vitlök, flingsalt från havet och färska kvistar rosmarin plockade direkt ur trädgården strax före en mysig middag.",
          "Hundratals ljusår utanför vårt solsystem fångar rymdteleskop upp svagt stjärnljus genom avlägsna atmosfärer och avslöjar spännande spår av moln, stormar och djupa hav på främmande planeter.",
          "God morgon! Kom du ihåg att ta med ett paraply till promenaden i gamla stan, eller ska vi stanna till vid hörnkaféet först tills den här snabba vårskuren drar förbi?",
          "Ta ett lugnt och djupt andetag in genom näsan medan du räknar till fyra, pausa mjukt ett stilla ögonblick och andas långsamt ut så att axlarna slappnar av.",
          "Fem snabba rävar sprang tidigt över den gamla stenbron med blanka mässingsnycklar i gryningen, medan klara bronsklockor ljöd mjukt över stilla daggvåta stigar bland gröna tallar.",
          "När röstteknik respekterar din integritet och körs lokalt i fickan utan internet förblir berättelser, språkövningar och vardagliga hjälpmedel snabba, trygga och alltid redo vart du än reser.",
        ),
      "da" to
        listOf(
          "Velkommen til Google AI Edge Gallery. Al tale bliver skabt helt offline direkte på din enhed, så du nemt kan lytte til tekster, justere afspilningshastigheden frit og gemme lydfiler.",
          "Ved solnedgang langs den nordlige kyst strøg lyset fra det gamle fyrtårn roligt hen over sølvfarvede bølger, mens fiskekutterne vendte trygt tilbage til havnen under gyldne skyer.",
          "Dagens vejrudsigt lover klar morgensol omkring toogtyve grader, en mild vestenvind midt på dagen samt spredte aftenbyger, der efterlader frisk og ren luft gennem hele den stille nat.",
          "Opmærksomhed til rejsende på lyntog firehundredeotte: ombordstigning begynder ved perron tolv klokken syv femogfyrre om morgenen. Hav venligst din billet klar, og hold afstand til den gule linje.",
          "Varmt surdejsbrød smager vidunderligt med en smule duftende olivenolie, blidt bagt hvidløg, flager af havsalt og friske kviste rosmarin plukket direkte fra køkkenhaven lige før aftensmaden.",
          "Flere hundrede lysår uden for vores solsystem opfanger rumteleskoper svagt stjernelys gennem fjerne atmosfærer og finder spændende spor af skyer, vinde og dybe oceaner på ukendte planeter.",
          "Godmorgen! Huskede du at tage en paraply med til vores gåtur gennem midtbyen, eller skal vi hellere smutte ind på caféen på hjørnet og vente til regnbygen driver væk?",
          "Tag en langsom og rolig indånding gennem næsen mens du tæller til fire, hold en blød pause et stille øjeblik, og pust langsomt ud så dine skuldre falder helt ned.",
          "Fem kvikke ræve krydsede den gamle stenbro kort før daggry, mens blanke messingnøgler og klare bronzeklokker lød rent gennem den kølige morgendis langs den stille skovsti.",
          "Når taleteknologi respekterer dit privatliv og kører lokalt i din lomme uden internet, forbliver højtlæsning, sprogtræning og nyttige hjælpemidler altid hurtige, trygge og lige ved hånden.",
        ),
      "nb" to
        listOf(
          "Velkommen til Google AI Edge Gallery. All tale skapes helt uten nettverk direkte på enheten din, slik at du kan lytte til tekster, finjustere tempoet og lagre WAV-lyd overalt.",
          "Ved solnedgang langs nordkysten sveipet det gamle fyrtårnet rolig over sølvfargede bølger mens små fiskebåter kom trygt inn til havnen under gylne og fiolette skyer på himmelen.",
          "Dagens værmelding lover klar morgensol rundt tjueto grader, en mild bris fra vest midt på dagen og lette regnbyger på kvelden som gir frisk, kjølig luft gjennom natten.",
          "Melding til passasjerer på ekspresstog fire hundre og åtte: ombordstigning starter på plattform tolv klokken sju førtifem om morgenen. Vennligst ha billetten klar og stå bak sikkerhetslinjen.",
          "Varmt surdeigsbrød smaker nydelig med litt god olivenolje, mykt bakt hvitløk, flak av havsalt og friske kvister rosmarin hentet rett fra urtehagen før middagen blir servert.",
          "Hundrevis av lysår utenfor vårt eget solsystem fanger romteleskoper opp svakt stjernelys gjennom fjerne atmosfærer og avslører tydelige spor etter skyer, vinder og dype hav på andre kloder.",
          "God morgen! Husket du å ta med paraply til spaserturen vår gjennom sentrum, eller skal vi gå innom den koselige kafeen på hjørnet til denne lille regnskuren gir seg?",
          "Pust rolig og sakte inn gjennom nesen mens du teller til fire, ta en stille liten pause og pust langsomt ut igjen slik at skuldrene og tankene dine slapper helt av.",
          "Fem raske rever smøg seg stille over den gamle steinbroen før soloppgang, mens blanke messingnøkler og dype bronseklokker klang klart gjennom morgentåken langs den fredelige skogsstien.",
          "Når stemmeteknologi tar vare på personvernet ditt og kjører rett i lommen uten internett, forblir opplesing av historier, språklæring og praktiske hjelpemidler alltid raske og helt pålitelige.",
        ),
      "fi" to
        listOf(
          "Tervetuloa Google AI Edge Galleryyn. Kaikki puhe syntetisoidaan täysin offline-tilassa suoraan puhelimellasi, joten voit kuunnella tekstejä luonnollisesti, säätää toistonopeutta ja tallentaa äänitiedostoja minne tahansa.",
          "Auringonlaskun aikaan pohjoisrannikolla vanhan majakan valokiila pyyhki rauhallisesti hopeisia aaltoja, kun kalastusveneet palasivat turvallisesti kotisatamaan meripihkan ja violetin väristen pilvien loisteessa.",
          "Tämän päivän sääennuste lupaa selkeää aamuaurinkoa noin kahdenkymmenenkahden asteen lämmössä, kevyttä länsituulta keskipäivällä sekä illalla lyhyitä sadekuuroja, jotka jättävät raikkaan ilman yöksi.",
          "Huomio pikajunan neljäsataakahdeksan matkustajat: nousu junaan alkaa raiteelta kaksitoista kello seitsemän neljäkymmentäviisi aamulla. Pitäkää lippunne valmiina ja odottakaa keltaisen turvaviivan takana.",
          "Lämmin hapanjuurileipä maistuu suussa sulavalta, kun sen pinnalle sivellään hyvää oliiviöljyä, makeaksi paahdettua valkosipulia, ripaus merisuolaa sekä tuoreita rosmariinin oksia puutarhasta ennen illallista.",
          "Satojen valovuosien päässä aurinkokunnastamme avaruusteleskoopit keräävät heikkoa tähtien valoa kaukaisten planeettojen kaasukehien läpi ja paljastavat tarkkoja vihjeitä pilvistä, tuulista ja syvistä valtameristä.",
          "Huomenta! Muistitko ottaa sateenvarjon mukaan keskustan kävelylenkille, vai piipahdammeko ensin kulmakahvilassa juomassa kupillisen kuumaa teetä, kunnes tämä äkillinen kevätkuuro menee nopeasti ohi?",
          "Hengitä nyt hitaasti ja tasaisesti sisään nenän kautta laskien mielessäsi neljään, pidätä hengitystä rauhallinen tuokio ja puhalla ilma pehmeästi ulos antaen hartioiden rentoutua täysin.",
          "Viisi vikkelää kettua juoksi ennen auringonnousua vanhan kivisillan yli, kun pronssikellojen kirkas sointi kaikui kasteisen mäntymetsän keskellä hiljaisen kylätien raikkaassa aamu-usvassa.",
          "Kun puheteknologia kunnioittaa yksityisyyttäsi ja toimii suoraan taskussasi ilman verkkoyhteyttä, tarinoiden kuuntelu, kielten harjoittelu ja arjen saavutettavuus pysyvät aina nopeina ja luotettavina.",
        ),
      "cs" to
        listOf(
          "Vítejte v Google AI Edge Gallery. Veškerá řeč vzniká zcela offline přímo ve vašem zařízení, takže si můžete kdykoli poslechnout text, plynule měnit rychlost přehrávání a ukládat zvukové soubory.",
          "Při západu slunce podél severního pobřeží klouzalo světlo starého majáku klidně po stříbrných vlnách, zatímco rybářské lodě vplouvaly zpět do přístavu pod oblohou plnou zlatých a fialových mraků.",
          "Dnešní předpověď slibuje jasné slunečné ráno kolem dvaadvaceti stupňů, mírný západní vítr v poledne a přeháňky k večeru, které zanechají příjemně svěží vzduch po celou klidnou noc.",
          "Upozornění pro cestující expresního vlaku číslo čtyři sta osm: nástup na nástupišti dvanáct začíná přesně v sedm hodin čtyřicet pět ráno. Prosíme připravte si jízdenky před odjezdem vlaku.",
          "Teplý kváskový chléb chutná skvěle s kapkou voňavého olivového oleje, pečeným česnekem, vločkami mořské soli a čerstvými snítkami rozmarýnu natrhanými přímo na zahradě před společnou večeří.",
          "Stovky světelných let za naší sluneční soustavou zachycují vesmírné dalekohledy slabé světlo hvězd procházející vzdálenými atmosférami a odhalují cenné stopy mraků, větrů i hlubokých oceánů cizích planet.",
          "Dobré ráno! Vzpomněl sis vzít deštník na dnešní procházku centrem města, nebo se nejdříve zastavíme v útulné kavárně na rohu a počkáme, až tahle jarní přeháňka přejde?",
          "Pomalu se zhluboka nadechněte nosem a počítejte v klidu do čtyř, krátce zadržte dech v tichém okamžiku a pak lehce vydechněte, aby se vaše ramena úplně uvolnila.",
          "Pět hbitých lišek přeběhlo před svítáním starý kamenný most, zatímco jasný zvuk bronzových zvonů se nesl nad ranní mlhou podél lesní stezky plné svěží rosy a tichých borovic.",
          "Když hlasová technologie chrání vaše soukromí a běží offline přímo v kapse, poslech příběhů, studium cizích jazyků i každodenní pomůcky zůstávají vždy rychlé, spolehlivé a skutečně vaše.",
        ),
      "sk" to
        listOf(
          "Vitajte v Google AI Edge Gallery. Celá reč sa vytvára úplne offline priamo v telefóne, takže si môžete pohodlne vypočuť text, plynulo nastaviť rýchlosť prehrávania a uložiť zvukový záznam.",
          "Pri západe slnka na severnom pobreží kĺzal lúč starého majáka pokojne po strieborných vlnách, kým sa rybárske člny vracali do prístavu pod oblohou zafarbenou zlatými a fialovými mrakmi.",
          "Dnešná predpoveď počasia sľubuje slnečné ráno okolo dvadsiatich dvoch stupňov, jemný západný vietor na poludnie a večerné prehánky, ktoré prinesú svieži a čistý vzduch do celej doliny.",
          "Upozornenie pre cestujúcich rýchlika číslo štyristo osem: nástup na dvanástom nástupišti sa začína ráno o siedmej hodine štyridsaťpäť. Prosíme pripravte si cestovné lístky ešte pred odchodom vlaku.",
          "Teplý kváskový chlieb chutí výborne s kvapkou kvalitného olivového oleja, pečeným cesnakom, štipkou morskej soli a čerstvými vetvičkami rozmarínu natrhanými zo záhrady pred večerou.",
          "Stovky svetelných rokov mimo našej slnečnej sústavy zachytávajú vesmírne teleskopy slabé svetlo vzdialených hviezd cez cudzie atmosféry a odhaľujú tak vzácne stopy po mrakoch a oceánoch iných svetov.",
          "Dobré ráno! Nezabudol si vziať dáždnik na dnešnú prechádzku starým mestom, alebo si najskôr sadneme do kaviarne na rohu a počkáme na teplý čaj, kým prehánka prejde?",
          "Pomaly sa nadýchnite nosom a v duchu napočítajte do štyroch, na krátky tichý okamih zastavte dych a potom zľahka vydýchnite, pričom necháte plecia aj myseľ úplne uvoľniť.",
          "Päť bystrých líšok prebehlo pred úsvitom cez starý kamenný most, kým sa čistý hlas bronzových zvonov ozýval rannou hmlou nad lesnou cestou plnou sviežej rosy a vysokých borovíc.",
          "Keď rečová technológia rešpektuje vaše súkromie a funguje bez internetu priamo vo vrecku, počúvanie príbehov, učenie cudzích jazykov a každodenné pomôcky ostávajú rýchle, spoľahlivé a vždy dostupné.",
        ),
      "hu" to
        listOf(
          "Üdvözlünk a Google AI Edge Gallery alkalmazásban. Minden hang teljes egészében internet nélkül, helyben készül az eszközödön, így természetes felolvasást hallgathatsz, állíthatod a sebességet, és WAV-fájlt menthetsz.",
          "Naplementekor az északi part mentén az öreg világítótorony fénye békésen suhant végig az ezüstös hullámokon, miközben a halászhajók arany és lila felhők alatt tértek vissza a kikötőbe.",
          "A mai előrejelzés szerint reggel derült napsütésre számíthatunk huszonkét fok körül, délben enyhe nyugati szél fúj majd, este pedig frissítő záporok tisztítják meg a levegőt éjszakára.",
          "Tisztelt utasaink! A négyszáznyolcas gyorsvonat beszállása reggel hét óra negyvenöt perckor kezdődik a tizenkettes vágányról. Kérjük, készítsék elő jegyüket, és álljanak a sárga sáv mögé.",
          "A meleg kovászos kenyér csodálatosan ízlik egy kevés illatos olívaolajjal, lassan sült fokhagymával, tengeri sóval és a konyhakertből frissen szedett rozmaringlevelekkel a közös vacsora előtt.",
          "Több száz fényévre a Naprendszerünktől az űrteleszkópok távoli csillagok halvány fényét vizsgálják idegen bolygók légkörén keresztül, értékes nyomokat találva felhőkről, szelekről és mély óceánokról.",
          "Jó reggelt! Eszedbe jutott esernyőt hozni a belvárosi sétánkhoz, vagy ugorjunk be előbb a sarki kávézóba egy forró italra, amíg ez a hirtelen tavaszi zápor elvonul felettünk?",
          "Végy egy lassú, mély levegőt az orrodon át négy nyugodt számolásig, állj meg egy csendes pillanatra, majd fújd ki lágyan, miközben a vállaid és minden siető gondolatod ellazul.",
          "Öt fürge róka szaladt át a régi kőhídon pirkadat előtt csillogó rézkulcsokkal, miközben bronzharangok tiszta hangja szállt a hajnali ködben a harmatos fenyőfák és csendes ösvények felett.",
          "Amikor a hangtechnológia tiszteletben tartja a magánéletedet és közvetlenül a zsebedben működik internet nélkül, a történetek hallgatása, a nyelvtanulás és a mindennapi segítség mindig gyors és megbízható marad.",
        ),
      "ro" to
        listOf(
          "Bine ați venit în Google AI Edge Gallery. Întreaga voce este generată complet offline direct pe telefonul dumneavoastră, permițând ascultarea textelor, reglarea vitezei și salvarea fișierelor WAV oriunde.",
          "La apus, de-a lungul coastei de nord, raza vechiului far aluneca liniștit peste valurile argintii în timp ce bărcile pescarilor se întorceau în port sub nori aurii și violeți.",
          "Prognoza de astăzi anunță o dimineață senină în jur de douăzeci și două de grade, o adiere ușoară din vest la prânz și ploi scurte seara care împrospătează aerul.",
          "Atenție călătorilor pentru trenul expres patru sute opt: îmbarcarea începe la peronul doisprezece la ora șapte și patruzeci și cinci dimineața. Vă rugăm să pregătiți biletele înainte de plecare.",
          "Pâinea caldă cu maia are un gust minunat atunci când este unsă ușor cu ulei de măsline parfumat, usturoi copt, sare de mare și frunze proaspete de rozmarin din grădină.",
          "La sute de ani-lumină dincolo de sistemul nostru solar, telescoapele spațiale captează lumina slabă a stelelor prin atmosfere îndepărtate și descoperă indicii despre nori, vânturi și oceane ascunse.",
          "Bună dimineața! Ți-ai amintit să aduci o umbrelă pentru plimbarea prin centrul vechi, sau preferi să intrăm mai întâi în cafeneaua din colț până trece această ploaie de primăvară?",
          "Inspiră lent și profund pe nas numărând calm până la patru, oprește-te o clipă într-o liniște blândă și expiră ușor lăsând umerii să se relaxeze complet chiar acum.",
          "Cinci vulpi sprintene au traversat podul vechi de piatră înainte de răsărit, în timp ce clopotele de bronz răsunau clar prin ceața răcoroasă a dimineții printre pini înalți și tăcuți.",
          "Când tehnologia vocală îți respectă intimitatea și rulează direct în buzunar fără internet, lectura poveștilor, exersarea limbilor străine și instrumentele de accesibilitate rămân mereu rapide și de încredere.",
        ),
      "bg" to
        listOf(
          "Добре дошли в Google AI Edge Gallery. Гласът се създава напълно офлайн директно на вашето устройство, за да слушате ясен говор, да променяте скоростта и да запазвате аудио файлове.",
          "По залез край северния бряг светлината на стария фар спокойно обхождаше сребристите вълни, докато рибарските лодки се прибираха в тихото пристанище под златни и виолетови облаци.",
          "Днешната прогноза предвижда слънчева сутрин с температура около двадесет и два градуса, лек западен вятър по обяд и кратки вечерни превалявания за свеж и прохладен въздух през нощта.",
          "Внимание пътници за експресен влак четиристотин и осем: качването започва от дванадесети перон точно в седем часа и четиридесет и пет сутринта. Моля пригответе билетите си предварително.",
          "Топлият домашен хляб с квас ухае чудесно, когато се поднесе с ароматен зехтин, печен чесън, морска сол и пресни клонки розмарин, откъснати направо от градината преди вечеря.",
          "На стотици светлинни години извън Слънчевата система космическите телескопи улавят слаба звездна светлина през далечни атмосфери и разкриват ценни следи от облаци, бури и океани на други планети.",
          "Добро утро! Сети ли се да вземеш чадър за разходката из стария град, или първо да влезем в уютното кафене на ъгъла, докато премине този пролетен дъжд?",
          "Поемете бавно и спокойно въздух през носа, докато броите до четири, задръжте за миг в пълна тишина и издишайте плавно, оставяйки раменете си напълно отпуснати.",
          "Пет пъргави лисици прекосиха стария каменен мост преди разсъмване, докато звънки бронзови камбани звучаха чисто сред утринната мъгла и росната горска пътека между високите борове.",
          "Когато гласовата технология пази личните ви данни и работи без интернет в джоба ви, слушането на истории, ученето на езици и помощните средства остават бързи и надеждни навсякъде.",
        ),
      "hr" to
        listOf(
          "Dobrodošli u Google AI Edge Gallery. Sav govor stvara se potpuno izvanmrežno na vašem uređaju, pa možete slušati jasan izgovor, prilagođavati brzinu reprodukcije i spremati WAV datoteke.",
          "U sumrak duž sjeverne obale svjetlo starog svjetionika mirno je prelazilo preko srebrnih valova dok su se ribarski brodovi vraćali u luku pod zlatnim i ljubičastim oblacima.",
          "Današnja prognoza najavljuje vedro jutro oko dvadeset dva stupnja, blagi zapadni povjetarac u podne te kratkotrajne večernje pljuskove koji će ostaviti svjež i čist zrak tijekom noći.",
          "Pažnja putnicima brzog vlaka broj četiristo osam: ukrcaj počinje na dvanaestom peronu u sedam sati i četrdeset pet minuta ujutro. Pripremite svoje karte prije polaska vlaka.",
          "Topli domaći kruh od kiselog tijesta sjajan je kad se lagano premaže mirisnim maslinovim uljem, pečenim češnjakom, prstohvatom morske soli i svježim grančicama ružmarina iz vrta prije večere.",
          "Stotinama svjetlosnih godina izvan Sunčeva sustava svemirski teleskopi bilježe slabo svjetlo zvijezda kroz daleke atmosfere i otkrivaju dragocjene tragove oblaka, vjetrova i oceana na drugim planetima.",
          "Dobro jutro! Jesi li se sjetio ponijeti kišobran za šetnju središtem grada, ili bismo najprije svratili u obližnji kafić na topli napitak dok ova proljetna kiša ne prođe?",
          "Udahnite polako i duboko kroz nos brojeći mirno do četiri, zastanite na trenutak u tišini, a zatim lagano izdahnite dopuštajući ramenima da se potpuno opuste bez žurbe.",
          "Pet hitrih lisica pretrčalo je stari kameni most prije zore dok su brončana zvona čisto zvonila u svježoj jutarnjoj magli iznad rosne šumske staze i visokih borova.",
          "Kada govorna tehnologija poštuje vašu privatnost i radi izravno u džepu bez interneta, slušanje priča, učenje novih jezika i alati za pristupačnost ostaju brzi i uvijek pouzdani.",
        ),
      "sl" to
        listOf(
          "Dobrodošli v Google AI Edge Gallery. Ves govor nastaja popolnoma brez povezave na vaši napravi, zato lahko poslušate tekoče branje, natančno spreminjate hitrost in shranjujete zvočne posnetke.",
          "Ob sončnem zahodu vzdolž severne obale je snop starega svetilnika mirno drsel čez srebrne valove, medtem ko so ribiški čolni varno pluli v pristanišče pod zlatimi oblaki.",
          "Današnja napoved obljublja jasno sončno jutro pri dvaindvajsetih stopinjah, rahel zahodni veter opoldne in kratke večerne plohe, ki bodo ponoči prinesle prijetno svež ter čist zrak.",
          "Obvestilo potnikom hitrega vlaka štiristo osem: vkrcanje na dvanajstem peronu se začne ob sedmih in petinštirideset minut zjutraj. Prosimo pripravite vozovnice in počakajte za rumeno črto.",
          "Topel drožni kruh ima čudovit okus, če ga rahlo pokapate z dišečim oljčnim oljem, pečenim česnom, morsko soljo in svežimi lističi rožmarina z vrta tik pred večerjo.",
          "Stotine svetlobnih let onkraj našega osončja vesoljski teleskopi lovijo šibko svetlobo zvezd skozi daljne atmosfere in odkrivajo dragocene sledi oblakov, vetrov ter globokih oceanov na tujih planetih.",
          "Dobro jutro! Ali si se spomnil vzeti dežnik za sprehod po starem mestnem jedru, ali naj najprej skočiva v kavarno na vogalu in počakava, da ploha mine?",
          "Počasi in globoko vdihnite skozi nos ter v mislih mirno preštejte do štiri, za hip zadržite dih v tišini in nato mehko izdihnite z popolnoma sproščenimi rameni.",
          "Pet živahnih lisic je pred zoro steklo čez stari kamniti most, medtem ko so bronasti zvonovi jasno doneli skozi jutranjo meglico nad rosno gozdno potjo med borovci.",
          "Ko govorna tehnologija spoštuje vašo zasebnost in deluje neposredno v žepu brez spleta, ostajajo branje zgodb, učenje jezikov in vsakdanji pripomočki vedno hitri, zanesljivi ter vaši.",
        ),
      "el" to
        listOf(
          "Καλώς ήρθατε στο Google AI Edge Gallery. Κάθε φωνή παράγεται εξ ολοκλήρου εκτός σύνδεσης στη συσκευή σας, επιτρέποντας φυσική αφήγηση, ομαλή ρύθμιση ταχύτητας και αποθήκευση ήχου WAV.",
          "Το δειλινό κατά μήκος της βόρειας ακτής, το φως του παλιού φάρου σάρωνε ήρεμα τα ασημένια κύματα καθώς οι ψαρόβαρκες επέστρεφαν στο λιμάνι κάτω από χρυσαφένια σύννεφα.",
          "Η σημερινή πρόγνωση προβλέπει καθαρό πρωινό ήλιο γύρω στους είκοσι δύο βαθμούς, ήπιο δυτικό αεράκι το μεσημέρι και σύντομες βραδινές βροχές που θα δροσίσουν την πόλη.",
          "Προσοχή στους επιβάτες της ταχείας αμαξοστοιχίας τετρακόσια οκτώ: η επιβίβαση στην αποβάθρα δώδεκα αρχίζει στις επτά και σαράντα πέντε το πρωί. Παρακαλούμε ετοιμάστε τα εισιτήριά σας.",
          "Το ζεστό προζυμένιο ψωμί γίνεται υπέροχο με λίγο αρωματικό ελαιόλαδο, ψημένο σκόρδο, νιφάδες θαλασσινού αλατιού και φρέσκα φύλλα δεντρολίβανου από τον κήπο λίγο πριν το βραδινό.",
          "Εκατοντάδες έτη φωτός πέρα από το ηλιακό μας σύστημα, τα διαστημικά τηλεσκόπια συλλαμβάνουν αμυδρό φως αστεριών μέσα από μακρινές ατμόσφαιρες ανακαλύπτοντας ενδείξεις νεφών και ωκεανών.",
          "Καλημέρα! Θυμήθηκες να πάρεις ομπρέλα για τη βόλτα μας στο ιστορικό κέντρο, ή να σταματήσουμε πρώτα στο καφέ της γωνίας μέχρι να περάσει η ανοιξιάτικη ψιχάλα;",
          "Πάρτε μια αργή βαθιά ανάσα από τη μύτη μετρώντας ήρεμα ως το τέσσερα, κρατήστε μια γαλήνια παύση και εκπνεύστε απαλά αφήνοντας τους ώμους σας να χαλαρώσουν εντελώς.",
          "Πέντε σβέλτες αλεπούδες πέρασαν τρέχοντας τη γέρικη πέτρινη γέφυρα πριν την αυγή, ενώ οι χάλκινες καμπάνες ηχούσαν καθαρά μέσα στη δροσερή πρωινή ομίχλη του δάσους.",
          "Όταν η τεχνολογία φωνής σέβεται την ιδιωτικότητά σας και λειτουργεί τοπικά χωρίς διαδίκτυο, η αφήγηση ιστοριών, η εκμάθηση γλωσσών και τα εργαλεία προσβασιμότητας παραμένουν πάντα αξιόπιστα.",
        ),
      "uk" to
        listOf(
          "Ласкаво просимо до Google AI Edge Gallery. Усе мовлення синтезується повністю офлайн на вашому пристрої, дозволяючи слухати виразне читання, плавно змінювати швидкість та зберігати WAV-файли.",
          "Надвечір уздовж північного узбережжя промінь старого маяка спокійно ковзав срібними хвилями, поки рибальські човни поверталися до затишної гавані під золотистими й фіолетовими хмарами вечірнього неба.",
          "Сьогоднішній прогноз обіцяє сонячний ранок близько двадцяти двох градусів, лагідний західний вітерець опівдні та короткі вечірні дощі, які принесуть свіже й прохолодне повітря на всю ніч.",
          "Увага пасажирам швидкого поїзда номер чотириста вісім: посадка на дванадцятій платформі розпочинається о сьомій годині сорок п'ять хвилин ранку. Будь ласка, підготуйте квитки перед відправленням.",
          "Теплий домашній хліб на заквасці смакує неперевершено, коли його змастити запашною оливковою олією, запеченим часником, дрібкою морської солі та свіжим розмарином із саду перед вечерею.",
          "За сотні світлових років від Сонячної системи космічні телескопи вловлюють слабке світло далеких зірок крізь чужі атмосфери та знаходять переконливі сліди хмар і глибоких океанів.",
          "Доброго ранку! Ви не забули взяти парасольку на прогулянку старим центром міста, чи спершу зайдемо до затишної кав'ярні на розі, поки не мине легкий весняний дощик?",
          "Зробіть повільний глибокий вдих носом, спокійно рахуючи до чотирьох, затримайтеся на коротку мить тиші й плавно видихніть, дозволяючи плечам повністю розслабитися без поспіху.",
          "Перед самим світанком п'ять прудких лисиць пробігли через старий кам'яний міст, поки дзвінкі бронзові дзвони чисто лунали в ранковому тумані над росяною лісовою стежкою між соснами.",
          "Коли мовні технології бережуть вашу приватність і працюють без мережі просто в кишені, читання книжок, вивчення мов і щоденні засоби доступності залишаються швидкими й надійними всюди.",
        ),
      "et" to
        listOf(
          "Tere tulemast Google AI Edge Gallery rakendusse. Kogu kõne sünteesitakse täielikult võrguühenduseta sinu seadmes, võimaldades kuulata selget lugemist, reguleerida tempot ning salvestada helifaile.",
          "Päikeseloojangul piki põhjarannikut libises vana tuletorni valgusvihk rahulikult üle hõbedaste lainete, samal ajal kui kalapaadid pöördusid turvaliselt kodusadamasse kuldsete ja violetsete pilvede all.",
          "Tänane ilmateade lubab selget hommikupäikest umbes kahekümne kahe kraadi juures, leebet läänetuult keskpäeval ning lühikesi õhtuseid hoovihmu, mis jätavad ööseks värske ja karge õhu.",
          "Tähelepanu kiirrongi nelisada kaheksa reisijatele: rongile minek kaheteistkümnendalt platvormilt algab hommikul kell seitse nelikümmend viis. Palun hoidke pilet valmis enne rongi väljumist.",
          "Soe juuretisesai maitseb imeliselt, kui määrida sellele pisut lõhnavat oliiviõli, röstitud küüslauku, meresoolahelbeid ning värskeid rosmariinioksi otse päikeselisest aiast enne õhtusööki.",
          "Sadu valgusaastaid väljaspool meie päikesesüsteemi püüavad kosmoseteleskoobid kaugete planeetide atmosfäärist läbi kumavat tähevalgust ning leiavad põnevaid jälgi pilvedest, tuultest ja ookeanidest.",
          "Tere hommikust! Kas mäletasid vanalinna jalutuskäigule vihmavarju kaasa võtta, või astume esmalt nurga pealt kohvikusse sisse ja ootame, kuni see kevadine vihmasabin möödub?",
          "Hinga rahulikult läbi nina sisse lugedes mõttes neljani, pea vaikuses üks lühike hetk pausi ja hinga seejärel pehmelt välja, lastes õlgadel täielikult lõdvestuda.",
          "Viis väledat rebast lippasid enne koitu üle vana kivisilla, samal ajal kui pronkskellade selge kõla kajas värskes hommikuudus kastese männimetsatee kohal.",
          "Kui kõnetehnoloogia austab sinu privaatsust ja töötab internetita otse taskus, püsivad lugude kuulamine, keeleõpe ja igapäevased abivahendid alati kiired, usaldusväärsed ja sinu kontrolli all.",
        ),
      "lv" to
        listOf(
          "Laipni lūdzam Google AI Edge Gallery lietotnē. Visa runa tiek radīta pilnībā bezsaistē jūsu tālrunī, ļaujot klausīties dabisku lasījumu, brīvi mainīt ātrumu un saglabāt WAV failus.",
          "Zelta stundā gar ziemeļu piekrasti vecās bākas stars mierīgi slīdēja pār sudrabotiem viļņiem, kamēr zvejas laivas atgriezās klusajā ostā zem dzintara un violetiem mākoņiem.",
          "Šodienas laika prognoze sola skaidru saulainu rītu ap divdesmit diviem grādiem, maigu rietumu vēju pusdienlaikā un īsu vakara lietu, kas atstās svaigu un dzestru gaisu naktī.",
          "Uzmanību ātrvilciena numur četrsimt astoņi pasažieriem: iekāpšana pie divpadsmitā perona sākas pulksten septiņos četrdesmit piecās minūtēs no rīta. Lūdzu sagatavojiet biļetes pirms izbraukšanas.",
          "Silta ierauga maize garšo brīnišķīgi, ja to viegli pārslaka ar smaržīgu olīveļļu, ceptu ķiploku, jūras sāli un svaigiem rozmarīna zariņiem no dārza tieši pirms vakariņām.",
          "Simtiem gaismas gadu aiz mūsu Saules sistēmas kosmosa teleskopi uztver vāju zvaigžņu gaismu caur tālām atmosfērām, atklājot aizraujošas liecības par mākoņiem, vējiem un plašiem okeāniem.",
          "Labrīt! Vai atcerējies paņemt līdzi lietussargu mūsu pastaigai pa vecpilsētu, vai vispirms ieiesim stūra kafejnīcā uz siltu tēju, līdz šis pavasara lietutiņš pāries?",
          "Lēni un mierīgi ievelc elpu caur degunu, skaitot galvā līdz četri, uz brīdi apstājies klusumā un tad maigi izelpo, ļaujot pleciem pilnībā atslābināties bez steigas.",
          "Piecas veiklas lapsas pirms rītausmas pārskrēja pāri vecajam akmens tiltam, kamēr bronzas zvani skanēja dzidri rīta miglā pār rasoto meža taku starp slaidām priedēm.",
          "Kad balss tehnoloģija ciena jūsu privātumu un darbojas bez interneta tieši kabatā, stāstu klausīšanās, valodu apguve un ikdienas piekļūstamības rīki vienmēr ir ātri un uzticami.",
        ),
      "lt" to
        listOf(
          "Sveiki atvykę į Google AI Edge Gallery. Visa kalba sukuriama visiškai neprisijungus jūsų telefone, todėl galite klausytis tekstų, laisvai reguliuoti greitį ir išsaugoti garso įrašus.",
          "Saulei leidžiantis palei šiaurinę pakrantę senojo švyturio šviesa ramiai slydo sidabrinėmis bangomis, o žvejų laivai saugiai grįžo į uostą po aukso ir violetiniais debesimis.",
          "Šiandienos orų prognozė žada giedrą saulėtą rytą apie dvidešimt du laipsnius, švelnų vakarų vėją vidurdienį ir trumpą vakarinį lietų, atnešiantį gaivų orą visai nakčiai.",
          "Dėmesio greitojo traukinio keturi šimtai aštuoni keleiviams: įlaipinimas dvyliktajame perone prasideda septintą valandą keturiasdešimt penkios minutės ryto. Prašome iš anksto pasiruošti bilietus prieš išvykstant.",
          "Šilta ruginio raugo duona gardžiausiai kvepia apšlakstyta aromatingu alyvuogių aliejumi, pagardinta keptu česnaku, jūros druska ir šviežiais rozmarino lapeliais iš sodo prieš vakarienę.",
          "Šimtus šviesmečių už mūsų Saulės sistemos ribų kosminiai teleskopai gaudo blankią žvaigždžių šviesą per tolimas atmosferas ir atranda vertingų užuominų apie debesis bei vandenynus.",
          "Labas rytas! Ar nepamiršai pasiimti skėčio mūsų pasivaikščiojimui po senamiestį, ar pirmiausia užsukime į kavinę ant kampo ir palaukime, kol praeis šis pavasarinis lietutis?",
          "Lėtai ir ramiai įkvėpkite pro nosį skaičiuodami iki keturių, trumpam sustokite tyloje, o tuomet švelniai iškvėpkite leisdami savo pečiams ir mintims visiškai atsipalaiduoti.",
          "Penkios vikrios lapės prieš aušrą perbėgo per seną akmeninį tiltą, kol skaidrūs bronziniai varpai skambėjo ryto rūke virš rasoto miško takelio tarp pušų.",
          "Kai balso technologija gerbia jūsų privatumą ir veikia kišenėje be interneto, pasakojimų klausymasis, kalbų mokymasis bei kasdieniai pagalbiniai įrankiai išlieka greiti ir patikimi visur.",
        ),
      "he" to
        listOf(
          "ברוכים הבאים לגלריית הבינה המלאכותית של גוגל. כל הדיבור מופק באופן מקומי ולא מקוון במכשיר שלכם, כך שתוכלו להאזין לטקסטים, לשנות מהירות בחופשיות ולשמור קובצי שמע.",
          "בשעת שקיעה לאורך החוף הצפוני חלפה אלומת המגדלור הישן בשלווה על פני גלי הכסף, בעוד סירות הדייגים שבות בבטחה לנמל תחת שמיים בגווני זהב וסגול.",
          "תחזית מזג האוויר להיום מבשרת על בוקר בהיר ונעים סביב עשרים ושתיים מעלות, רוח מערבית קלה בצהריים וגשם קצר בערב שיותיר אוויר רענן ונקי.",
          "שימו לב נוסעי הרכבת המהירה מספר ארבע מאות ושמונה: העלייה מרציף שתים עשרה תחל בשעה שבע ארבעים וחמש בבוקר. אנא הכינו את הכרטיסים מראש לפני היציאה.",
          "לחם מחמצת חם מרגיש נפלא כשמורחים עליו מעט שמן זית ריחני, שום צלוי, פתיתי מלח ים ועלי רוזמרין טריים שנקטפו מהגינה רגע לפני ארוחת הערב.",
          "מאות שנות אור מחוץ למערכת השמש שלנו קולטים טלסקופי חלל אור כוכבים חלש העובר באטמוספרות רחוקות וחושפים רמזים מרתקים על עננים ואוקיינוסים בעולמות אחרים.",
          "בוקר טוב! האם זכרת להביא מטרייה להליכה שלנו במרכז העיר העתיקה, או שנעצור קודם בבית הקפה בפינה לשתייה חמה עד שהגשם האביבי יחלוף?",
          "קחו שאיפה איטית ועמוקה דרך האף בספירה רגועה עד ארבע, עיצרו לרגע שקט ושליו, ואז נשפו בעדינות ותנו לכתפיים שלכם להירגע לחלוטין כעת.",
          "חמישה שועלים זריזים חצו בריצה את גשר האבן העתיק לפני עלות השחר, בעוד פעמוני הברונזה מצלצלים בבהירות בתוך ערפל הבוקר הרענן בין עצי האורן.",
          "כשטכנולוגיית קול מכבדת את פרטיותכם ופועלת ישירות בכיס ללא אינטרנט, האזנה לסיפורים, תרגול שפות חדשות וכלי נגישות יומיומיים נשארים מהירים ואמינים בכל מקום.",
        ),
    )

  private val SUBTAG_ALIASES: Map<String, String> =
    mapOf(
      "cmn" to "zh",
      "in" to "id",
      "iw" to "he",
      "no" to "nb",
    )

  /**
   * Resolves the 10-sample pool matching [languageCode] (e.g. `"en-US"`, `"fr-CA"`, `"zh-CN"`),
   * trying full lowercase tag first (`"fr-ca"`), then canonical ISO 639-1 subtag (`"fr"`), and
   * falling back to English when a regional pack has no custom entry.
   */
  fun samplesForLanguage(languageCode: String?): List<String> {
    val sanitized = languageCode?.trim()?.replace('_', '-')?.lowercase(Locale.ROOT).orEmpty()
    if (sanitized.isEmpty()) return samplesByLanguageSubtag.getValue("en")
    samplesByLanguageSubtag[sanitized]?.let { return it }
    val rawPrimary = sanitized.substringBefore('-')
    val canonical = SUBTAG_ALIASES[rawPrimary] ?: rawPrimary
    return samplesByLanguageSubtag[canonical] ?: samplesByLanguageSubtag.getValue("en")
  }

  /**
   * Picks a random sample sentence for [languageCode], avoiding [excluding] whenever alternative
   * entries exist in the 10-item pool so repeated taps cycle through fresh examples.
   */
  fun randomSampleForLanguage(
    languageCode: String?,
    excluding: String? = null,
    random: Random = Random.Default,
  ): String {
    val pool = samplesForLanguage(languageCode)
    val prev = excluding?.trim().orEmpty()
    val candidates =
      if (prev.isEmpty()) {
        pool
      } else {
        pool.filterNot { it == prev }.ifEmpty { pool }
      }
    return candidates[random.nextInt(candidates.size)]
  }
}
