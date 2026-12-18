package com.financeapp.data.categorize

/**
 * The bundled cold-start lexicons, embedded as CSV text.
 *
 * They live as string constants (not classpath resource files) because the shared module has no
 * resource-loading infrastructure for non-Compose assets, and embedding keeps the data fully
 * available to pure `commonMain` code and to `commonTest` with no `expect`/`actual` plumbing and no
 * new dependency. The format is still plain `key,categoryName` CSV parsed by [ColdStartKnowledge].
 *
 * Every `categoryName` must match a leaf (or category) name in
 * `com.financeapp.data.seed.DefaultCategories`; names the user doesn't have are skipped at runtime.
 */
internal object ColdStartData {

    /**
     * OFX `<SIC>` merchant-category codes → category name. Card issuers populate this field with the
     * standard 4-digit MCC, so this table is what makes the first credit-card import broadly useful
     * before any per-user model exists. Codes map to a canonical leaf (or, when the MCC is generic,
     * the parent category); [ColdStartKnowledge] resolves the name against the user's own categories.
     */
    val SIC_CSV = """
        sicCode,categoryName
        5411,Groceries
        5422,Groceries
        5441,Groceries
        5451,Groceries
        5462,Groceries
        5499,Groceries
        5300,Groceries
        5811,Restaurants
        5812,Restaurants
        5813,Alcohol & Bars
        5814,Fast Food
        5921,Alcohol & Bars
        5541,Gas & Fuel
        5542,Gas & Fuel
        5172,Gas & Fuel
        5983,Gas & Fuel
        5531,Auto Maintenance
        5532,Auto Maintenance
        5533,Auto Maintenance
        7542,Auto Maintenance
        7531,Auto Repairs
        7534,Auto Repairs
        7535,Auto Repairs
        7538,Auto Repairs
        7549,Auto Repairs
        7523,Parking
        4784,Tolls
        4011,Public Transit
        4111,Public Transit
        4112,Public Transit
        4131,Public Transit
        4789,Public Transit
        4121,Rideshare/Taxi
        4511,Airfare
        4582,Airfare
        7011,Hotels
        7012,Hotels
        7512,Car Rental
        7513,Car Rental
        7519,Car Rental
        4411,Vacation Activities
        4457,Vacation Activities
        4722,Vacation Activities
        5611,Clothing
        5621,Clothing
        5631,Clothing
        5641,Clothing
        5651,Clothing
        5655,Clothing
        5661,Clothing
        5691,Clothing
        5699,Clothing
        5948,Clothing
        7296,Clothing
        5045,Electronics
        5732,Electronics
        5734,Electronics
        5946,Electronics
        5712,Household Items
        5713,Household Items
        5714,Household Items
        5719,Household Items
        5722,Household Items
        5311,Household Items
        5331,Household Items
        5399,Household Items
        5931,Household Items
        5943,Household Items
        5200,Home Improvement
        5211,Home Improvement
        5231,Home Improvement
        5251,Home Improvement
        5261,Home Improvement
        1711,Repairs & Maintenance
        1731,Repairs & Maintenance
        1750,Repairs & Maintenance
        1799,Repairs & Maintenance
        5947,Gifts Given
        5992,Gifts Given
        5942,Books
        5735,Music
        5733,Hobbies
        5945,Hobbies
        5949,Hobbies
        5970,Hobbies
        5940,Sports
        5941,Sports
        7941,Sports
        7992,Sports
        7933,Sports
        7997,Gym/Fitness
        7832,Movies & Shows
        7841,Movies & Shows
        7922,Concerts/Events
        7929,Concerts/Events
        7991,Vacation Activities
        7996,Vacation Activities
        7998,Vacation Activities
        7999,Vacation Activities
        7993,Games
        7994,Games
        4899,Cable/Streaming
        4814,Phone/Mobile
        4815,Phone/Mobile
        4812,Phone/Mobile
        4816,Internet
        4900,Utilities
        5912,Pharmacy/Prescriptions
        5122,Pharmacy/Prescriptions
        5975,Doctor/Medical
        5976,Doctor/Medical
        8011,Doctor/Medical
        8031,Doctor/Medical
        8041,Doctor/Medical
        8049,Doctor/Medical
        8050,Doctor/Medical
        8062,Doctor/Medical
        8071,Doctor/Medical
        8099,Doctor/Medical
        8021,Dentist
        8042,Vision/Eyecare
        8043,Vision/Eyecare
        7230,Haircuts
        7297,Spa/Massage
        7298,Spa/Massage
        7299,Personal Care
        5977,Cosmetics
        0742,Vet Bills
        5995,Pet Supplies
        8211,Tuition
        8220,Tuition
        8241,Tuition
        8244,Tuition
        8249,Tuition
        8299,Tuition
        8351,Childcare
        8398,Donations & Charity
        8661,Donations & Charity
        6011,ATM Fees
        6012,Bank Fees
        6051,Bank Fees
        6300,Insurance
        5960,Insurance
        5964,Shopping
        5965,Shopping
        5967,Shopping
        5969,Shopping
        5999,Shopping
    """.trimIndent()

    /**
     * Merchant-name keywords → category name. Brands, plus generic words that name the kind of
     * business ("pizza", "pharmacy", "parking"). Matched as whole words after normalizing both sides
     * (see ColdStartKnowledge.normalize: case, apostrophes, ampersands and punctuation don't matter);
     * the longest matching keyword wins ("animal hospital" over "hospital", "costco gas" over "costco").
     */
    val MERCHANT_KEYWORDS_CSV = """
        keyword,categoryName
        starbucks,Coffee Shops
        dunkin,Coffee Shops
        peets,Coffee Shops
        philz,Coffee Shops
        mcdonald,Fast Food
        burger king,Fast Food
        wendys,Fast Food
        taco bell,Fast Food
        chipotle,Fast Food
        subway,Fast Food
        chick-fil-a,Fast Food
        popeyes,Fast Food
        uber eats,Fast Food
        doordash,Fast Food
        grubhub,Fast Food
        shell,Gas & Fuel
        chevron,Gas & Fuel
        exxon,Gas & Fuel
        mobil,Gas & Fuel
        texaco,Gas & Fuel
        arco,Gas & Fuel
        valero,Gas & Fuel
        costco,Groceries
        safeway,Groceries
        kroger,Groceries
        trader joe,Groceries
        whole foods,Groceries
        aldi,Groceries
        publix,Groceries
        wegmans,Groceries
        walmart,Household Items
        target,Household Items
        home depot,Home Improvement
        lowes,Home Improvement
        ace hardware,Home Improvement
        best buy,Electronics
        netflix,Cable/Streaming
        hulu,Cable/Streaming
        disney plus,Cable/Streaming
        hbo max,Cable/Streaming
        youtube,Cable/Streaming
        amazon prime,Cable/Streaming
        spotify,Music
        pandora,Music
        comcast,Internet
        xfinity,Internet
        verizon,Phone/Mobile
        att wireless,Phone/Mobile
        uber,Rideshare/Taxi
        lyft,Rideshare/Taxi
        delta air,Airfare
        southwest air,Airfare
        united airlines,Airfare
        american airlines,Airfare
        marriott,Hotels
        hilton,Hotels
        hyatt,Hotels
        airbnb,Hotels
        cvs,Pharmacy/Prescriptions
        walgreens,Pharmacy/Prescriptions
        rite aid,Pharmacy/Prescriptions
        planet fitness,Gym/Fitness
        la fitness,Gym/Fitness
        equinox,Gym/Fitness
        petco,Pet Supplies
        petsmart,Pet Supplies
        chewy,Pet Food
        steam games,Games
        playstation,Games
        xbox,Games
        nintendo,Games
        gamestop,Games
        audible,Books
        amc,Movies & Shows
        regal cinemas,Movies & Shows
        cinemark,Movies & Shows
        amazon,Shopping
        coffee,Coffee Shops
        espresso,Coffee Shops
        roasters,Coffee Shops
        roastery,Coffee Shops
        cafe,Coffee Shops
        tim hortons,Coffee Shops
        dutch bros,Coffee Shops
        caribou coffee,Coffee Shops
        blue bottle,Coffee Shops
        coffee bean,Coffee Shops
        pizza,Restaurants
        pizzeria,Restaurants
        taqueria,Restaurants
        sushi,Restaurants
        ramen,Restaurants
        pho,Restaurants
        thai,Restaurants
        bistro,Restaurants
        grill,Restaurants
        kitchen,Restaurants
        restaurant,Restaurants
        diner,Restaurants
        steakhouse,Restaurants
        trattoria,Restaurants
        cantina,Restaurants
        noodle,Restaurants
        bbq,Restaurants
        olive garden,Restaurants
        applebees,Restaurants
        chilis,Restaurants
        red robin,Restaurants
        cheesecake factory,Restaurants
        pf changs,Restaurants
        buffalo wild wings,Restaurants
        ihop,Restaurants
        dennys,Restaurants
        outback,Restaurants
        texas roadhouse,Restaurants
        panera,Restaurants
        dominos,Restaurants
        pizza hut,Restaurants
        papa johns,Restaurants
        sweetgreen,Restaurants
        cava,Restaurants
        burger,Fast Food
        five guys,Fast Food
        in n out,Fast Food
        shake shack,Fast Food
        panda express,Fast Food
        jack in the box,Fast Food
        sonic drive,Fast Food
        arbys,Fast Food
        kfc,Fast Food
        dairy queen,Fast Food
        jimmy johns,Fast Food
        jersey mikes,Fast Food
        wingstop,Fast Food
        carls jr,Fast Food
        whataburger,Fast Food
        del taco,Fast Food
        little caesars,Fast Food
        qdoba,Fast Food
        raising canes,Fast Food
        brewing,Alcohol & Bars
        brewery,Alcohol & Bars
        taproom,Alcohol & Bars
        tavern,Alcohol & Bars
        pub,Alcohol & Bars
        bar,Alcohol & Bars
        saloon,Alcohol & Bars
        liquor,Alcohol & Bars
        wine,Alcohol & Bars
        spirits,Alcohol & Bars
        total wine,Alcohol & Bars
        bevmo,Alcohol & Bars
        grocery,Groceries
        supermarket,Groceries
        albertsons,Groceries
        heb,Groceries
        meijer,Groceries
        food lion,Groceries
        sprouts,Groceries
        harris teeter,Groceries
        ralphs,Groceries
        vons,Groceries
        giant eagle,Groceries
        stop shop,Groceries
        hy vee,Groceries
        winco,Groceries
        save mart,Groceries
        smart final,Groceries
        h mart,Groceries
        costco gas,Gas & Fuel
        fuel,Gas & Fuel
        bp,Gas & Fuel
        sunoco,Gas & Fuel
        citgo,Gas & Fuel
        marathon,Gas & Fuel
        speedway,Gas & Fuel
        phillips 66,Gas & Fuel
        conoco,Gas & Fuel
        wawa,Gas & Fuel
        sheetz,Gas & Fuel
        quiktrip,Gas & Fuel
        circle k,Gas & Fuel
        kwik trip,Gas & Fuel
        racetrac,Gas & Fuel
        pilot travel,Gas & Fuel
        loves travel,Gas & Fuel
        gas station,Gas & Fuel
        parking,Parking
        parkmobile,Parking
        paybyphone,Parking
        spothero,Parking
        laz parking,Parking
        parking garage,Parking
        toll,Tolls
        tolls,Tolls
        ezpass,Tolls
        e zpass,Tolls
        fastrak,Tolls
        sunpass,Tolls
        good to go,Tolls
        transit,Public Transit
        metro transit,Public Transit
        amtrak,Public Transit
        clipper,Public Transit
        ventra,Public Transit
        taxi,Rideshare/Taxi
        cab,Rideshare/Taxi
        jiffy lube,Auto Maintenance
        valvoline,Auto Maintenance
        oil change,Auto Maintenance
        tire,Auto Maintenance
        tires,Auto Maintenance
        discount tire,Auto Maintenance
        car wash,Auto Maintenance
        autozone,Auto Maintenance
        oreilly auto,Auto Maintenance
        napa auto,Auto Maintenance
        pep boys,Auto Maintenance
        auto parts,Auto Maintenance
        pharmacy,Pharmacy/Prescriptions
        drugs,Pharmacy/Prescriptions
        drug store,Pharmacy/Prescriptions
        duane reade,Pharmacy/Prescriptions
        hospital,Doctor/Medical
        medical,Doctor/Medical
        clinic,Doctor/Medical
        urgent care,Doctor/Medical
        pediatrics,Doctor/Medical
        physicians,Doctor/Medical
        labcorp,Doctor/Medical
        quest diagnostics,Doctor/Medical
        pet hospital,Vet Bills
        animal hospital,Vet Bills
        veterinary,Vet Bills
        vet clinic,Vet Bills
        banfield,Vet Bills
        vca,Vet Bills
        dental,Dentist
        dentist,Dentist
        orthodontics,Dentist
        optometry,Vision/Eyecare
        optical,Vision/Eyecare
        eye care,Vision/Eyecare
        warby parker,Vision/Eyecare
        barber,Haircuts
        barbershop,Haircuts
        salon,Haircuts
        great clips,Haircuts
        supercuts,Haircuts
        sport clips,Haircuts
        sephora,Cosmetics
        ulta,Cosmetics
        fitness,Gym/Fitness
        gym,Gym/Fitness
        yoga,Gym/Fitness
        crossfit,Gym/Fitness
        orangetheory,Gym/Fitness
        peloton,Gym/Fitness
        ymca,Gym/Fitness
        24 hour fitness,Gym/Fitness
        city light,Electric
        electric,Electric
        energy,Electric
        power,Electric
        con edison,Electric
        duke energy,Electric
        pge,Electric
        water,Water & Sewer
        sewer,Water & Sewer
        public utilities,Water & Sewer
        centurylink,Internet
        spectrum,Internet
        cox communications,Internet
        frontier communications,Internet
        optimum,Internet
        google fiber,Internet
        t mobile,Phone/Mobile
        att,Phone/Mobile
        sprint,Phone/Mobile
        mint mobile,Phone/Mobile
        cricket wireless,Phone/Mobile
        visible,Phone/Mobile
        verizon wireless,Phone/Mobile
        verizon wrls,Phone/Mobile
        disneyplus,Cable/Streaming
        disney,Cable/Streaming
        paramount,Cable/Streaming
        peacock,Cable/Streaming
        sling,Cable/Streaming
        max com,Cable/Streaming
        apple tv,Cable/Streaming
        ikea,Household Items
        bed bath,Household Items
        wayfair,Household Items
        dollar tree,Household Items
        dollar general,Household Items
        family dollar,Household Items
        five below,Household Items
        big lots,Household Items
        container store,Household Items
        hardware,Home Improvement
        menards,Home Improvement
        true value,Home Improvement
        nordstrom,Clothing
        uniqlo,Clothing
        old navy,Clothing
        gap,Clothing
        tj maxx,Clothing
        marshalls,Clothing
        ross stores,Clothing
        kohls,Clothing
        macys,Clothing
        zara,Clothing
        h m,Clothing
        nike,Clothing
        banana republic,Clothing
        jcrew,Clothing
        rei,Clothing
        micro center,Electronics
        newegg,Electronics
        apple store,Electronics
        books,Books
        bookstore,Books
        book co,Books
        barnes noble,Books
        kindle,Books
        cinema,Movies & Shows
        cinemas,Movies & Shows
        theatre,Movies & Shows
        theater,Movies & Shows
        regal,Movies & Shows
        fandango,Movies & Shows
        amc theatres,Movies & Shows
        hotel,Hotels
        inn,Hotels
        resort,Hotels
        suites,Hotels
        holiday inn,Hotels
        hampton inn,Hotels
        best western,Hotels
        sheraton,Hotels
        westin,Hotels
        vrbo,Hotels
        booking com,Hotels
        motel,Hotels
        airlines,Airfare
        air lines,Airfare
        airways,Airfare
        alaska air,Airfare
        jetblue,Airfare
        spirit airl,Airfare
        frontier airlines,Airfare
        rent a car,Car Rental
        hertz,Car Rental
        avis,Car Rental
        enterprise rent,Car Rental
        budget rent,Car Rental
        national car,Car Rental
        alamo,Car Rental
        turo,Car Rental
        pet supplies,Pet Supplies
        red cross,Donations & Charity
        donation,Donations & Charity
        charity,Donations & Charity
        church,Donations & Charity
        unicef,Donations & Charity
        salvation army,Donations & Charity
        payroll,Salary & Wages
        geico,Auto Insurance
        progressive,Auto Insurance
        allstate,Auto Insurance
        state farm,Auto Insurance
        turbotax,Tax Preparation
        hr block,Tax Preparation
        taxact,Tax Preparation
        irs,Federal Tax
        usataxpymt,Federal Tax
        us treasury,Federal Tax
    """.trimIndent()
}
