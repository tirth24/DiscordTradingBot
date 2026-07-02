import net.dv8tion.jda.api.EmbedBuilder;
import net.dv8tion.jda.api.JDA;
import net.dv8tion.jda.api.JDABuilder;
import net.dv8tion.jda.api.events.interaction.command.SlashCommandInteractionEvent;
import net.dv8tion.jda.api.hooks.ListenerAdapter;
import net.dv8tion.jda.api.interactions.commands.OptionType;
import net.dv8tion.jda.api.interactions.commands.build.Commands;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import com.google.gson.reflect.TypeToken;

import java.awt.Color;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.lang.reflect.Type;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

public class TradingBot extends ListenerAdapter {

    // Persistent storage for user watchlists (Simulating a Database)
    private final Map<String, List<String>> userWatchlists = new HashMap<>();

    // Temporary memory to store prices so we don't spam the API
    private final Map<String, CachedQuote> priceCache = new HashMap<>();

    class CachedQuote {
        String price;
        String changePct;
        long fetchTime;

        CachedQuote(String price, String changePct, long fetchTime) {
            this.price = price;
            this.changePct = changePct;
            this.fetchTime = fetchTime;
        }
    }

    public TradingBot() {
        loadWatchlist(); // Reloads data from 'watchlists.json' on startup
    }

    public static void main(String[] args) {
        // Double check your token string remains fresh inside the Discord Portal
        String botToken = "MTUwMzk3NDQxODkzNjg5MzU1MA.GW_Ys5.SIuSZp1r0PDUOLsOV5_w0sWxHcevVA4QCU6h7k";

        TradingBot myBot = new TradingBot();

        try {
            // Boot JDA cleanly without requesting heavy messaging intents we don't need for slash tasks
            JDA jda = JDABuilder.createDefault(botToken)
                    .addEventListeners(myBot)
                    .build();

            // --- REGISTERING PROFESSIONAL COMMAND SUITE ---
            jda.updateCommands().addCommands(
                    Commands.slash("price", "Get live price of a single stock")
                            .addOption(OptionType.STRING, "symbol", "Ticker (e.g. AAPL or RELIANCE.BSE)", true),

                    Commands.slash("watchlist_add", "Save a stock to your personal portfolio")
                            .addOption(OptionType.STRING, "symbol", "Ticker to save", true),

                    Commands.slash("watchlist_view", "See live prices for your entire saved list"),

                    Commands.slash("risk", "Calculate position size based on your risk rules")
                            .addOption(OptionType.NUMBER, "capital", "Your total trading capital", true)
                            .addOption(OptionType.NUMBER, "risk_percent", "Percentage you want to risk (e.g. 1 for 1%)", true)
                            .addOption(OptionType.NUMBER, "entry", "Your entry price", true)
                            .addOption(OptionType.NUMBER, "stoploss", "Your stop loss price", true)
            ).queue();
            
            System.out.println("🟢 TirthMarketPro is successfully online with Caching Engine Active!");
        } catch (Exception e) {
            System.err.println("❌ Initial Boot Error: " + e.getMessage());
        }
    }

    @Override
    public void onSlashCommandInteraction(SlashCommandInteractionEvent event) {
        String apiKey = "TOEZFG3WDUP95MX8";

        // --- 1. SINGLE PRICE COMMAND ---
        if (event.getName().equals("price")) {
            String symbol = event.getOption("symbol").getAsString().toUpperCase();
            event.deferReply().queue();
            fetchAndSendSinglePrice(event, symbol, apiKey);
        }

        // --- 2. ADD TO WATCHLIST ---
        else if (event.getName().equals("watchlist_add")) {
            String symbol = event.getOption("symbol").getAsString().toUpperCase();
            String userId = event.getUser().getId();

            userWatchlists.putIfAbsent(userId, new ArrayList<>());
            List<String> myList = userWatchlists.get(userId);

            if (!myList.contains(symbol)) {
                myList.add(symbol);
                saveWatchlist();
                event.reply("✅ Added *" + symbol + "* to your watchlist!").queue();
            } else {
                event.reply("⚠️ *" + symbol + "* is already saved.").setEphemeral(true).queue();
            }
        }

        // --- 3. BATCH WATCHLIST VIEWER (With Caching & Throttling) ---
        else if (event.getName().equals("watchlist_view")) {
            String userId = event.getUser().getId();
            List<String> myList = userWatchlists.get(userId);

            if (myList == null || myList.isEmpty()) {
                event.reply("📂 Your watchlist is empty. Use /watchlist_add first.").queue();
                return;
            }

            event.deferReply().queue();

            EmbedBuilder embed = new EmbedBuilder();
            embed.setTitle("🚀 Your Live Portfolio");
            embed.setColor(Color.CYAN);
            StringBuilder report = new StringBuilder();
            HttpClient client = HttpClient.newHttpClient();

            for (String symbol : myList) {
                long now = System.currentTimeMillis();
                CachedQuote cached = priceCache.get(symbol);

                // If we fetched this stock less than 30 minutes ago, use the cached data
                if (cached != null && (now - cached.fetchTime) < 1800000) {
                    String emoji = cached.changePct.startsWith("-") ? "📉" : "📈";
                    report.append(emoji).append(" *").append(symbol).append("*: ₹").append(cached.price)
                            .append(" (").append(cached.changePct).append(") [Cached]\n");
                    continue; // Skip the Alpha Vantage API entirely
                }

                try {
                    // 12.5 seconds prevents hitting the "5 per minute" Alpha Vantage limit
                    Thread.sleep(12500);

                    String url = "https://www.alphavantage.co/query?function=GLOBAL_QUOTE&symbol=" + symbol + "&apikey=" + apiKey;
                    HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).build();
                    HttpResponse<String> response = client.send(request, HttpResponse.BodyHandlers.ofString());

                    System.out.println("DEBUG ALPHA VANTAGE (WATCHLIST) [" + symbol + "]: " + response.body());
                    JsonObject json = JsonParser.parseString(response.body()).getAsJsonObject();

                    // BUGFIX: Swapped out broken .isEmpty() with accurate .entrySet().isEmpty() checker logic
                    if (json.has("Global Quote") && !json.getAsJsonObject("Global Quote").entrySet().isEmpty()) {
                        JsonObject quote = json.getAsJsonObject("Global Quote");
                        String price = quote.get("05. price").getAsString();
                        String changePct = quote.get("10. change percent").getAsString();
                        String emoji = changePct.startsWith("-") ? "📉" : "📈";

                        // Save to cache for next time
                        priceCache.put(symbol, new CachedQuote(price, changePct, now));

                        report.append(emoji).append(" *").append(symbol).append("*: ₹").append(price)
                                .append(" (").append(changePct).append(")\n");
                    } else if (json.has("Information")) {
                        report.append("❌ *").append(symbol).append("**: API Limit Hit\n");
                    } else {
                        report.append("❌ *").append(symbol).append("**: Not Found (Free Tier Restriction?)\n");
                    }
                } catch (Exception e) {
                    report.append("❌ *").append(symbol).append("**: Network Error\n");
                }
            }
            embed.setDescription(report.toString());
            embed.setFooter("MarketTrackerBot | GCET Engineering Project");
            event.getHook().sendMessageEmbeds(embed.build()).queue();
        }

        // --- 4. RISK MANAGEMENT CALCULATOR ---
        else if (event.getName().equals("risk")) {
            double capital = event.getOption("capital").getAsDouble();
            double riskPct = event.getOption("risk_percent").getAsDouble();
            double entry = event.getOption("entry").getAsDouble();
            double stopLoss = event.getOption("stoploss").getAsDouble();

            double amountAtRisk = capital * (riskPct / 100.0);
            double riskPerShare = entry - stopLoss;

            if (riskPerShare <= 0) {
                event.reply("❌ Invalid Setup: Stop Loss must be below Entry for a Buy trade.").setEphemeral(true).queue();
                return;
            }

            int quantity = (int) (amountAtRisk / riskPerShare);
            double totalInvestment = quantity * entry;

            EmbedBuilder eb = new EmbedBuilder();
            eb.setTitle("⚖️ Risk Management Plan");
            eb.setColor(Color.ORANGE);
            eb.addField("Max Risk Amount", "₹" + amountAtRisk, true);
            eb.addField("Recommended Quantity", "*" + quantity + " Shares*", true);
            eb.addField("Total Capital Required", "₹" + totalInvestment, false);
            eb.setFooter("Calculated by MarketTrackerBot | Protect your capital first.");

            event.replyEmbeds(eb.build()).queue();
        }
    }

    // --- UTILITY METHODS: FILE STORAGE & SINGLE FETCH ---

    private void fetchAndSendSinglePrice(SlashCommandInteractionEvent event, String symbol, String apiKey) {
        String url = "https://www.alphavantage.co/query?function=GLOBAL_QUOTE&symbol=" + symbol + "&apikey=" + apiKey;
        HttpClient client = HttpClient.newHttpClient();
        HttpRequest request = HttpRequest.newBuilder().uri(URI.create(url)).build();

        client.sendAsync(request, HttpResponse.BodyHandlers.ofString())
                .thenApply(HttpResponse::body)
                .thenAccept(jsonResponse -> {
                    try {
                        System.out.println("DEBUG ALPHA VANTAGE [" + symbol + "]: " + jsonResponse);

                        JsonObject json = JsonParser.parseString(jsonResponse).getAsJsonObject();

                        // BUGFIX: Swapped out broken .isEmpty() with accurate .entrySet().isEmpty() checker logic
                        if (json.has("Global Quote") && !json.getAsJsonObject("Global Quote").entrySet().isEmpty()) {
                            JsonObject quote = json.getAsJsonObject("Global Quote");
                            String price = quote.get("05. price").getAsString();
                            String changePct = quote.get("10. change percent").getAsString();

                            EmbedBuilder eb = new EmbedBuilder();
                            eb.setTitle("📊 " + symbol);
                            eb.addField("Price", "₹" + price, true);
                            eb.addField("Day Change", changePct, true);
                            eb.setColor(changePct.startsWith("-") ? Color.RED : Color.GREEN);
                            event.getHook().sendMessageEmbeds(eb.build()).queue();
                        } else if (json.has("Information")) {
                            event.getHook().sendMessage("❌ API Error: Rate limit hit (5 requests/minute). Please wait.").queue();
                        } else {
                            event.getHook().sendMessage("❌ API Error: Alpha Vantage could not find this stock. Try AAPL to verify your key works.").queue();
                        }
                    } catch (Exception e) {
                        event.getHook().sendMessage("❌ Network Error: Could not parse market data.").queue();
                    }
                });
    }

    private void saveWatchlist() {
        try (FileWriter writer = new FileWriter("watchlists.json")) {
            new com.google.gson.Gson().toJson(userWatchlists, writer);
            System.out.println("💾 Watchlist backed up to local storage.");
        } catch (Exception e) {
            System.err.println("Save Error: " + e.getMessage());
        }
    }

    private void loadWatchlist() {
        File file = new File("watchlists.json");
        if (!file.exists()) return;
        try (FileReader reader = new FileReader(file)) {
            Type type = new TypeToken<HashMap<String, List<String>>>(){}.getType();
            Map<String, List<String>> data = new com.google.gson.Gson().fromJson(reader, type);
            if (data != null) userWatchlists.putAll(data);
            System.out.println("✅ Persistent data synced.");
        } catch (Exception e) {
            System.err.println("Load Error: " + e.getMessage());
        }
    }
}