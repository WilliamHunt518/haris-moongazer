#include "Develop.h"

#include "ImageUtils.h"
#include "Misc/Base64.h"

namespace
{
	constexpr int32 Block = 16;   // pixels: what a video codec works in
	constexpr int32 Tile = 512;   // of the noise
	constexpr int32 AtOnce = 4;   // so many pictures of a feed are on their way to HARIS: a further one is left out

	struct FSpeck { int8 Y, B, R; };

	/** Noise to be looked up, 32 being one standard deviation: fine in brightness, and in blotches in colour as sensors have it. */
	const TArray<FSpeck>& Specks()
	{
		static const TArray<FSpeck> Made = []
		{
			FRandomStream Luck(1);
			const auto Bell = [&Luck] { double Sum = 0; for (int32 I = 0; I < 6; ++I) Sum += Luck.FRand(); return (Sum - 3) * UE_SQRT_2; };
			TArray<float> Raw[3];
			for (TArray<float>& One : Raw)
			{
				One.SetNumUninitialized(Tile * Tile);
				for (float& F : One) F = Bell();
			}
			const auto At = [](int32 X, int32 Y) { return (Y & (Tile - 1)) * Tile + (X & (Tile - 1)); };
			TArray<FSpeck> Out;
			Out.SetNumUninitialized(Tile * Tile);
			const auto Whole = [](double V) { return static_cast<int8>(FMath::Clamp(FMath::RoundToInt(V * 32), -127, 127)); };
			for (int32 Y = 0; Y < Tile; ++Y)
			{
				for (int32 X = 0; X < Tile; ++X)
				{
					const float Fine = 0.8 * Raw[0][At(X, Y)] + 0.42 * (Raw[0][At(X + 1, Y)] + Raw[0][At(X, Y + 1)]);
					double Blue = 0, Red = 0;
					for (int32 J = -1; J <= 1; ++J)
					{
						for (int32 I = -1; I <= 1; ++I)
						{
							Blue += Raw[1][At(X + I, Y + J)] / 3;
							Red += Raw[2][At(X + I, Y + J)] / 3;
						}
					}
					Out[At(X, Y)] = { Whole(Fine), Whole(Blue), Whole(Red) };
				}
			}
			return Out;
		}();
		return Made;
	}

	uint8 Byte(int32 V) { return static_cast<uint8>(FMath::Clamp(V, 0, 255)); }
	int32 Luma(const FColor& C) { return (C.R * 77 + C.G * 150 + C.B * 29) >> 8; }

	/** Each pixel is the average of what it covers. */
	void Shrink(const TArray<FColor>& From, const FIntPoint& Is, TArray<FColor>& To, const FIntPoint& Size)
	{
		if (Is == Size)
		{
			To = From;
			return;
		}
		To.SetNumUninitialized(Size.X * Size.Y);
		TArray<float> Row;
		Row.SetNumUninitialized(Is.X * 4);
		const double Tall = static_cast<double>(Is.Y) / Size.Y, Wide = static_cast<double>(Is.X) / Size.X;
		for (int32 Y = 0; Y < Size.Y; ++Y)
		{
			FMemory::Memzero(Row.GetData(), Row.Num() * sizeof(float));
			const double Top = Y * Tall, Bottom = Top + Tall;
			for (int32 V = FMath::FloorToInt(Top); V < FMath::Min(Is.Y, FMath::CeilToInt(Bottom)); ++V)
			{
				const float Part = (FMath::Min(Bottom, V + 1.0) - FMath::Max(Top, static_cast<double>(V))) / Tall;
				const uint8* RESTRICT In = reinterpret_cast<const uint8*>(&From[V * Is.X]);
				float* RESTRICT Sum = Row.GetData();
				for (int32 I = 0; I < Is.X * 4; ++I)
				{
					Sum[I] += In[I] * Part;
				}
			}
			for (int32 X = 0; X < Size.X; ++X)
			{
				const double Left = X * Wide, Right = Left + Wide;
				float Sum[4] = { 0.5f, 0.5f, 0.5f, 0.5f };
				for (int32 U = FMath::FloorToInt(Left); U < FMath::Min(Is.X, FMath::CeilToInt(Right)); ++U)
				{
					const float Part = (FMath::Min(Right, U + 1.0) - FMath::Max(Left, static_cast<double>(U))) / Wide;
					for (int32 I = 0; I < 4; ++I) Sum[I] += Row[U * 4 + I] * Part;
				}
				To[Y * Size.X + X] = FColor(Byte(Sum[2]), Byte(Sum[1]), Byte(Sum[0]), Byte(Sum[3]));
			}
		}
	}

	/** The style of the picture and the noise of its sensor. Quality is the link's: a codec short of bits drops the noise first. */
	void Expose(TArray<FColor>& Pixels, const FIntPoint& Size, EStyle Style, double Dark, double Noise, double Quality, FRandomStream& Luck)
	{
		const bool bHeat = Style == EStyle::Thermal || Style == EStyle::ThermalBlack, bNight = Style == EStyle::Night;
		FColor Tube[256];         // the green screen of night vision, that lifts what is dark
		uint8 Rim[256];           // and how it falls off towards the edge of its round tube, by the square of the distance
		int32 Amount[256];        // of noise, by how light it is: the darker, the more it shows
		const double Sigma = Noise * FMath::Lerp(0.3, 1.0, Quality) * (bHeat ? 9 : FMath::Lerp(5.0, 30.0, FMath::Pow(Dark, 1.5)) * (bNight ? 1.5 : 1));
		for (int32 I = 0; I < 256; ++I)
		{
			Amount[I] = FMath::RoundToInt(Sigma * (1.25 - 0.75 * I / 255) * 8); // 32 to a deviation times 8 is a shift by 8
			const double Light = 1 - FMath::Pow(1 - FMath::Pow(I / 255.0, 2.2), FMath::Pow(2.0, 1.5 * Dark)), L = FMath::Min(1.0, FMath::Pow(Light, 0.8) * 1.3), L3 = L * L * L;
			const auto Show = [&](double Low, double High) { return Byte(FMath::RoundToInt(255 * FMath::Pow(L * FMath::Lerp(Low, High, L3), 1 / 2.2))); };
			Tube[I] = FColor(Show(0.1, 0.7), Show(0.95, 1), Show(0.2, 0.75));
			Rim[I] = Byte(FMath::RoundToInt(255 * FMath::Pow(1 - 0.75 * FMath::SmoothStep(0.45, 1.05, I / 255.0), 1 / 2.2)));
		}
		const TArray<FSpeck>& Speck = Specks();
		const int32 OffX = Luck.RandHelper(Tile), OffY = Luck.RandHelper(Tile);
		const double Half = 0.25 * (static_cast<double>(Size.X) * Size.X + static_cast<double>(Size.Y) * Size.Y);
		for (int32 Y = 0; Y < Size.Y; ++Y)
		{
			FColor* Row = &Pixels[Y * Size.X];
			const FSpeck* Line = &Speck[((Y + OffY) & (Tile - 1)) * Tile];
			for (int32 X = 0; X < Size.X; ++X)
			{
				FColor& P = Row[X];
				const FSpeck& N = Line[(X + OffX) & (Tile - 1)];
				if (bHeat)
				{
					const int32 V = Style == EStyle::Thermal ? P.A : 255 - P.A;
					const uint8 Grey = Byte(V + ((N.Y * Amount[V] + 128) >> 8));
					P = FColor(Grey, Grey, Grey);
					continue;
				}
				const int32 L = Luma(P), Much = Amount[L], Bright = (N.Y * Much + 128) >> 8;
				if (bNight)
				{
					const double DX = X + 0.5 - Size.X / 2, DY = Y + 0.5 - Size.Y / 2;
					const int32 Fall = Rim[FMath::Min(255, static_cast<int32>((DX * DX + DY * DY) / Half * 255))];
					const FColor& G = Tube[Byte(L + Bright)];
					P = FColor(G.R * Fall / 255, G.G * Fall / 255, G.B * Fall / 255);
					continue;
				}
				P = FColor(Byte(P.R + Bright + ((N.R * Much) >> 8)), Byte(P.G + Bright - (((N.B + N.R) * Much) >> 10)), Byte(P.B + Bright + ((N.B * Much) >> 8)));
			}
		}
	}

	/** Blocks that hardly changed aren't sent: the other end keeps the old ones. Some are lost on the way.
	    @return how much the picture changes, as the mean difference from the one before */
	double Send(FFeed& Feed, TArray<FColor>& Pixels, const FIntPoint& Size, double Quality)
	{
		if (Feed.LastSize != Size)
		{
			Feed.Last = Pixels;
			Feed.LastSize = Size;
			return 0;
		}
		const double Same = 14 * FMath::Square(1 - Quality);
		double Change = 0;
		int32 Blocks = 0;
		for (int32 Top = 0; Top < Size.Y; Top += Block)
		{
			const int32 Bottom = FMath::Min(Top + Block, Size.Y);
			for (int32 Left = 0; Left < Size.X; Left += Block)
			{
				const int32 Right = FMath::Min(Left + Block, Size.X);
				int32 Sum = 0, Count = 0;
				for (int32 Y = Top; Y < Bottom; Y += 2)
				{
					for (int32 X = Left + (Y / 2 & 1); X < Right; X += 2)
					{
						Sum += FMath::Abs(Luma(Pixels[Y * Size.X + X]) - Luma(Feed.Last[Y * Size.X + X]));
						++Count;
					}
				}
				const double Mean = Count ? static_cast<double>(Sum) / Count : 0;
				Change += Mean;
				++Blocks;
				if (Mean < Same && Feed.Luck.FRand() > 0.02) // each is sent now and then all the same
				{
					for (int32 Y = Top; Y < Bottom; ++Y)
					{
						FMemory::Memcpy(&Pixels[Y * Size.X + Left], &Feed.Last[Y * Size.X + Left], (Right - Left) * sizeof(FColor));
					}
				}
			}
		}
		if (Quality < 0.35 && Feed.Luck.FRand() < (0.35 - Quality) * 0.5)
		{
			// A piece is lost: from somewhere on, some rows of blocks come from the picture before, and beside their place
			const int32 Rows = (Size.Y + Block - 1) / Block, From = Feed.Luck.RandHelper(Rows), Many = Feed.Luck.RandRange(1, 5), Aside = Feed.Luck.RandRange(-4, 4) * Block;
			for (int32 Y = From * Block; Y < FMath::Min(Size.Y, (From + Many) * Block); ++Y)
			{
				for (int32 X = 0; X < Size.X; ++X)
				{
					Pixels[Y * Size.X + X] = Feed.Last[Y * Size.X + FMath::Clamp(X + Aside, 0, Size.X - 1)];
				}
			}
		}
		Feed.Last = Pixels;
		return Change / FMath::Max(1, Blocks);
	}
}

void Develop::All(FNegative& Negative)
{
	if (Negative.Light)
	{
		int64 Sum = 0;
		for (int32 I = 0; I < Negative.Pixels.Num(); I += 7) Sum += Negative.Pixels[I].G;
		*Negative.Light = Sum / 255.f / (Negative.Pixels.Num() / 7 + 1);
	}
	for (const FNegative::FTake& Take : Negative.Takes)
	{
		FFeed& Feed = *Take.Feed;
		const double Began = FPlatformTime::Seconds(), Quality = FMath::Clamp(Take.Wish.Quality, 0.0, 1.0);
		FScopeLock Mine(&Feed.Making);
		--Feed.Working;
		if (Negative.Number <= Feed.Number)
		{
			continue; // a later one was faster
		}
		if (Feed.Number == 0)
		{
			Feed.Luck.Initialize(GetTypeHash(Take.Wish.Id));
		}
		Feed.Number = Negative.Number;
		if (Began < Feed.Frozen)
		{
			continue;
		}
		if (Quality < 0.35 && Feed.Luck.FRand() < (0.35 - Quality) * 0.12)
		{
			Feed.Frozen = Began + Feed.Luck.FRandRange(0.5, 1.2);
			continue;
		}
		// With fewer bits to spend the picture is smaller, and the page draws it as large as ever. Sixteen to a block
		const double Part = Quality >= 1 ? 1 : 0.22 + 0.78 * FMath::Pow(Quality, 0.8);
		FIntPoint Size(Take.Wish.Width, Take.Wish.Height);
		if (Part < 1)
		{
			Size.X = FMath::Max(6, FMath::RoundToInt(Take.Wish.Width * Part / Block)) * Block;
			Size.Y = FMath::Max(2, FMath::RoundToInt(static_cast<double>(Size.X) * Take.Wish.Height / Take.Wish.Width / 2)) * 2;
		}
		TArray<FColor> Pixels;
		Shrink(Negative.Pixels, Negative.Size, Pixels, Size);
		Expose(Pixels, Size, Take.Wish.Style, Negative.Dark, Negative.Noise, Quality, Feed.Luck);
		const double Change = Send(Feed, Pixels, Size, Quality);
		// So many bits a second: what moves needs more of them, so each block gets fewer
		const double Fine = (Quality >= 1 ? 74 : FMath::Lerp(10.0, 66.0, Quality)) / (1 + Change / FMath::Lerp(14.0, 45.0, Quality));
		TArray64<uint8> Jpeg;
		if (FImageUtils::CompressImage(Jpeg, TEXT("jpg"), FImageView(Pixels.GetData(), Size.X, Size.Y), FMath::Clamp(FMath::RoundToInt(Fine), 6, 90)))
		{
			const FString Picture = FBase64::Encode(Jpeg.GetData(), static_cast<uint32>(Jpeg.Num()));
			const double Now = FPlatformTime::Seconds();
			Feed.Began = Feed.Made++ == 0 ? Now : Feed.Began;
			Feed.Bytes += Jpeg.Num();
			Feed.Late += Now - Negative.Drawn;
			Feed.Work += Now - Began;
			if (Feed.Flying < AtOnce)
			{
				++Feed.Flying;
				Negative.Send(Take.Feed, Take.Wish.Id, TEXT("{") + Negative.From + FString::Printf(TEXT(", \"ms\": %.0f, \"picture\": \""), 1000 * (Now - Negative.Drawn)) + Picture + TEXT("\"}"));
			}
		}
	}
}
