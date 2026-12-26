#include "Panels.h"

#include "CanvasItem.h"
#include "Companion.h"
#include "Engine/Canvas.h"
#include "Engine/Engine.h"
#include "Engine/Texture2D.h"
#include "Engine/TextureRenderTarget2D.h"
#include "EngineUtils.h"
#include "GameFramework/PlayerController.h"
#include "Materials/MaterialInstanceDynamic.h"
#include "Misc/CommandLine.h"
#include "Misc/Parse.h"
#include "Place.h"
#include "UnrealClient.h"
#include "Vehicle.h"
#include "Viewer.h"

namespace
{
	const FLinearColor Back(0.006f, 0.017f, 0.031f), Panel(0.012f, 0.032f, 0.055f), Pale(0.55f, 0.66f, 0.74f), Amber(0.9f, 0.28f, 0.02f), Lost(0.2f, 0.2f, 0.2f);
	constexpr double Gap = 6;
	constexpr int32 Chartful = 512; // pixels of the map

	FBox2D Fit(const FBox2D& In, double Aspect)
	{
		const FVector2D Room = In.GetSize(), Size(FMath::Min(Room.X, Room.Y * Aspect), FMath::Min(Room.Y, Room.X / Aspect));
		return FBox2D(In.GetCenter() - Size / 2, In.GetCenter() + Size / 2);
	}
}

void APanels::BeginPlay()
{
	Super::BeginPlay();
	FString Any;
	bWanted = !FParse::Param(FCommandLine::Get(), TEXT("Free")) && !FParse::Value(FCommandLine::Get(), TEXT("Follow="), Any) && !FParse::Value(FCommandLine::Get(), TEXT("View="), Any)
		&& !FParse::Value(FCommandLine::Get(), TEXT("Film="), Any);
	FParse::Value(FCommandLine::Get(), TEXT("Shots="), Shots);
	Look = LoadObject<UMaterialInterface>(nullptr, TEXT("/Game/Look/Panel.Panel"), nullptr, LOAD_NoWarn);
}

bool APanels::AreShown(const UWorld* World)
{
	const APlayerController* Player = World ? World->GetFirstPlayerController() : nullptr;
	const APanels* Mine = Player ? Cast<APanels>(Player->GetHUD()) : nullptr;
	return Mine && Mine->AreShown();
}

void APanels::Tick(float DeltaSeconds)
{
	Super::Tick(DeltaSeconds);
	if (!Companion)
	{
		TActorIterator<ACompanion> First(GetWorld());
		Companion = First ? *First : nullptr;
	}
	const double Now = FPlatformTime::Seconds();
	Seen = Companion && !Companion->Panes().IsEmpty() ? Now : Seen;
	bAny = Seen > 0 && Now - Seen < 2; // a page that changes from one camera to another has none for a moment
	APlayerController* Player = GetOwningPlayerController();
	if (!Player)
	{
		return;
	}
	if (Player->WasInputKeyJustPressed(EKeys::V))
	{
		bWanted = !bWanted;
	}
	FVector2D Mouse;
	if (AreShown() && Player->WasInputKeyJustPressed(EKeys::LeftMouseButton) && Player->GetMousePosition(Mouse.X, Mouse.Y))
	{
		for (const auto& [At, Id] : Spots)
		{
			if (At.IsInside(Mouse))
			{
				Chosen = Id;
			}
		}
	}
	if (!Shots.IsEmpty() && Now >= NextShot)
	{
		NextShot = Now + 3;
		FScreenshotRequest::RequestScreenshot(Shots / FString::Printf(TEXT("window%04d.png"), Shot++), true, false);
	}
	if (Companion)
	{
		Companion->Inquire(AreShown());
	}
}

void APanels::Words(const FString& Text, double X, double Y, const FLinearColor& Colour, float Scale)
{
	DrawText(Text, Colour, X, Y, GEngine->GetMediumFont(), Scale);
}

void APanels::DrawPane(const FPane& Pane, const FBox2D& At, bool bLarge)
{
	const FVector2D Size = At.GetSize();
	if (Pane.Film && Pane.Film->GetResource())
	{
		if (Pane.Style == EStyle::Ordinary || !Look)
		{
			FCanvasTileItem Tile(At.Min, Pane.Film->GetResource(), Size, FLinearColor::White);
			Tile.BlendMode = SE_BLEND_Opaque;
			Canvas->DrawItem(Tile);
		}
		else
		{
			TObjectPtr<UMaterialInstanceDynamic>& Mine = Looks.FindOrAdd(Pane.Id);
			if (!Mine)
			{
				Mine = UMaterialInstanceDynamic::Create(Look, this);
			}
			Mine->SetTextureParameterValue(TEXT("Film"), Pane.Film);
			Mine->SetScalarParameterValue(TEXT("Style"), static_cast<float>(Pane.Style));
			Mine->SetScalarParameterValue(TEXT("Dark"), Pane.Dark);
			FCanvasTileItem Tile(At.Min, Mine->GetRenderProxy(), Size, FVector2D::ZeroVector, FVector2D::UnitVector);
			Canvas->DrawItem(Tile);
		}
	}
	const FString Name = Pane.Agent == TEXT("HUB") ? FString(TEXT("Hub")) : Pane.Agent;
	const FString Text = Name + TEXT("  ") + Pane.What;
	float Wide = 0, Tall = 0;
	const float Scale = bLarge ? 1.2f : 1;
	GetTextSize(Text, Wide, Tall, GEngine->GetMediumFont(), Scale);
	DrawRect(FLinearColor(0.005f, 0.015f, 0.03f, 0.7f), At.Min.X, At.Min.Y, Wide + 16, Tall + 8);
	Words(Text, At.Min.X + 8, At.Min.Y + 4, FLinearColor::White, Scale);
}

void APanels::Chart(const APlace& Place)
{
	Charted = &Place;
	Ground = UTexture2D::CreateTransient(Chartful, Chartful, PF_B8G8R8A8);
	if (!Ground)
	{
		return;
	}
	Ground->SRGB = true;
	FTexture2DMipMap& Mip = Ground->GetPlatformData()->Mips[0];
	FColor* To = static_cast<FColor*>(Mip.BulkData.Lock(LOCK_READ_WRITE));
	const double Side = 2 * Place.Reach() / Chartful;
	for (int32 Y = 0; Y < Chartful; ++Y)
	{
		for (int32 X = 0; X < Chartful; ++X)
		{
			const double East = (X + 0.5) * Side - Place.Reach(), South = (Y + 0.5) * Side - Place.Reach();
			const FLinearColor Open(0.045f, 0.075f, 0.06f), Trees(0.012f, 0.045f, 0.03f), Built(0.10f, 0.115f, 0.13f);
			*To++ = (Place.IsCovered(East, South) ? Built : FMath::Lerp(Open, Trees, static_cast<float>(FMath::Clamp(Place.WoodAt(East, South), 0.0, 1.0)))).ToFColor(true);
		}
	}
	Mip.BulkData.Unlock();
	Ground->UpdateResource();
}

void APanels::DrawMap(const FBox2D& At, const FString& Marked)
{
	const APlace* Place = Companion->Where();
	const TMap<FString, TObjectPtr<AVehicle>>& All = Companion->Everybody();
	DrawRect(Panel, At.Min.X, At.Min.Y, At.GetSize().X, At.GetSize().Y);
	if (!Place || All.IsEmpty())
	{
		return;
	}
	if (Charted.Get() != Place)
	{
		Chart(*Place);
	}
	FBox2D Round(ForceInit);
	for (const auto& [Id, Vehicle] : All)
	{
		Round += FVector2D(Vehicle->GetActorLocation());
	}
	// As much as shows every vehicle. North, which is minus Y here, is up
	const FVector2D Size = At.GetSize(), Middle = Round.GetCenter();
	const double Scale = FMath::Min(Size.X / FMath::Max(20000.0, Round.GetSize().X * 1.35), Size.Y / FMath::Max(20000.0, Round.GetSize().Y * 1.35)); // pixels for a centimetre
	const auto On = [&](const FVector2D& World) { return At.GetCenter() + (World - Middle) * Scale; };
	if (Ground && Ground->GetResource())
	{
		const double Reach = Place->Reach();
		const FBox2D Whole(On(FVector2D(-Reach)), On(FVector2D(Reach)));
		const FBox2D Shown(FVector2D::Max(Whole.Min, At.Min), FVector2D::Min(Whole.Max, At.Max));
		if (Shown.Max.X > Shown.Min.X && Shown.Max.Y > Shown.Min.Y)
		{
			FCanvasTileItem Tile(Shown.Min, Ground->GetResource(), Shown.GetSize(), (Shown.Min - Whole.Min) / Whole.GetSize(), (Shown.Max - Whole.Min) / Whole.GetSize(), FLinearColor::White);
			Tile.BlendMode = SE_BLEND_Opaque;
			Canvas->DrawItem(Tile);
		}
	}
	for (const auto& [Id, Vehicle] : All)
	{
		const FVector2D Spot = On(FVector2D(Vehicle->GetActorLocation()));
		const double Yaw = FMath::DegreesToRadians(Vehicle->GetActorRotation().Yaw);
		const auto Corner = [&](double Angle, double Far) { return Spot + FVector2D(FMath::Cos(Yaw + Angle), FMath::Sin(Yaw + Angle)) * Far; };
		const bool bIt = Id == Marked;
		FCanvasTriangleItem Shape(Corner(0, bIt ? 12 : 9), Corner(2.5, bIt ? 8 : 6), Corner(-2.5, bIt ? 8 : 6), GWhiteTexture);
		Shape.SetColor(bIt ? Amber : Vehicle->IsWingman() ? FLinearColor(0.2f, 0.8f, 0.35f) : FLinearColor::White);
		Canvas->DrawItem(Shape);
		Words(Id, Spot.X + 11, Spot.Y - 8, bIt ? FLinearColor::White : Pale, 0.85f);
	}
	// How long 100 m or so are
	double Long = 100;
	while (Long * 100 * Scale < 40)
	{
		Long *= Long == 200 || Long == 2000 ? 2.5 : 2;
	}
	const double Y = At.Max.Y - 10;
	DrawRect(FLinearColor::White, At.Min.X + 10, Y, Long * 100 * Scale, 2);
	Words(FString::Printf(TEXT("%.0f m"), Long), At.Min.X + 10, Y - 19, Pale, 0.85f);
}

void APanels::DrawFigures(const FBox2D& At, const FPane& Pane)
{
	DrawRect(Panel, At.Min.X, At.Min.Y, At.GetSize().X, At.GetSize().Y);
	TArray<TPair<FString, FString>> Figures;
	const bool bHub = Pane.Agent == TEXT("HUB");
	const FString Of = bHub ? Companion->AimedAt() : Pane.Agent;
	const TObjectPtr<AVehicle>* Vehicle = Companion->Everybody().Find(Of);
	Figures.Add({ bHub ? TEXT("HUB LOOKS AT") : TEXT("VEHICLE"), Of.IsEmpty() ? FString(TEXT("-")) : Of });
	if (Vehicle && Companion->Where())
	{
		double Lat, Lng, Height;
		Companion->Where()->Whereabouts((*Vehicle)->GetActorLocation(), Lat, Lng, Height);
		Figures.Add({ TEXT("SPEED"), FString::Printf(TEXT("%.1f m/s"), (*Vehicle)->Going().Size2D() / 100) });
		Figures.Add({ TEXT("HEIGHT"), FString::Printf(TEXT("%.0f m"), FMath::Max(0.0, Height)) });
		Figures.Add({ TEXT("HEADING"), FString::Printf(TEXT("%03d"), static_cast<int32>(FMath::RoundToInt(FRotator::ClampAxis((*Vehicle)->GetActorRotation().Yaw + 90)) % 360)) });
	}
	if (const ACompanion::FKnown* Known = Companion->Known(Of))
	{
		Figures.Add({ TEXT("BATTERY"), FString::Printf(TEXT("%.0f%%"), 100 * Known->Battery) });
		Figures.Add({ TEXT("FROM HUB"), FString::Printf(TEXT("%.0f m"), Known->Distance) });
		Figures.Add({ TEXT("LINK"), FString::Printf(TEXT("%.0f%%"), 100 * Known->Link) });
	}
	const double Each = At.GetSize().X / 7;
	for (int32 I = 0; I < Figures.Num(); ++I)
	{
		Words(Figures[I].Key, At.Min.X + 14 + I * Each, At.Min.Y + 7, Pale, 0.8f);
		Words(Figures[I].Value, At.Min.X + 14 + I * Each, At.Min.Y + 24, FLinearColor::White, 1.5f);
	}
}

void APanels::DrawHUD()
{
	Super::DrawHUD();
	if (!Canvas || !GEngine)
	{
		return;
	}
	Spots.Reset();
	const double Wide = Canvas->ClipX, Tall = Canvas->ClipY;
	if (AreShown() && Companion)
	{
		DrawRect(Back, 0, 0, Wide, Tall);
		TArray<FPane> Panes = Companion->Panes();
		// The one somebody clicked on, or else the pilot's, or else the first that is large
		int32 Large = Panes.IndexOfByPredicate([this](const FPane& One) { return One.Id == Chosen; });
		const FString Pilot = Companion->Pilot();
		Large = Large != INDEX_NONE ? Large : Panes.IndexOfByPredicate([&Pilot](const FPane& One) { return One.Agent == Pilot && !One.bSmall; });
		Large = Large != INDEX_NONE ? Large : Panes.IndexOfByPredicate([](const FPane& One) { return !One.bSmall; });
		Large = FMath::Max(Large, 0);
		const double Side = FMath::Clamp(Wide * 0.235, 160.0, 460.0), Below = 58;
		const FBox2D Main(FVector2D(Gap, Gap), FVector2D(Wide - Side - 2 * Gap, Tall - Below - 2 * Gap));
		FString Marked;
		double Low = Tall;
		if (Panes.IsValidIndex(Large))
		{
			// At the top, and the figures right under it
			const FBox2D Middle = Fit(Main, 16 / 9.0), At = Middle.ShiftBy(FVector2D(0, Main.Min.Y - Middle.Min.Y));
			DrawPane(Panes[Large], At, true);
			DrawFigures(FBox2D(FVector2D(Gap, At.Max.Y + Gap), FVector2D(Wide - Side - 2 * Gap, At.Max.Y + Gap + Below)), Panes[Large]);
			Low = At.Max.Y + Gap + Below;
			Marked = Panes[Large].Agent == TEXT("HUB") ? Companion->AimedAt() : Panes[Large].Agent;
		}
		const double Left = Wide - Side - Gap, MapTall = Side * 0.72;
		DrawMap(FBox2D(FVector2D(Left, Gap), FVector2D(Left + Side, Gap + MapTall)), Marked);
		// The rest: first below the map, then in a row under the figures, and if they are more still, smaller below the map
		const int32 Many = Panes.Num() - 1;
		const double Top = 2 * Gap + MapTall, Room = Tall - Gap - Top, RowTop = Low + Gap, RowTall = Tall - Gap - RowTop, RowWide = RowTall * 16 / 9;
		const int32 InRow = RowTall < 90 ? 0 : FMath::FloorToInt((Wide - Side - 2 * Gap) / (RowWide + Gap));
		const int32 Easily = FMath::Max(1, FMath::FloorToInt((Room + Gap) / (Side * 9 / 16 + Gap)));
		const int32 Beside = Many - FMath::Min(InRow, FMath::Max(0, Many - Easily));
		int32 Columns = 1;
		double Width = 0;
		for (int32 C = 1; C <= 3 && Beside > 0; ++C)
		{
			const int32 Rows = FMath::DivideAndRoundUp(Beside, C);
			const double W = FMath::Min((Side - (C - 1) * Gap) / C, ((Room - (Rows - 1) * Gap) / Rows) * 16 / 9);
			if (W > Width)
			{
				Width = W;
				Columns = C;
			}
		}
		for (int32 I = 0, N = 0; I < Panes.Num(); ++I)
		{
			if (I == Large)
			{
				continue;
			}
			const bool bBeside = N < Beside;
			const FVector2D At = bBeside ? FVector2D(Left + (N % Columns) * (Width + Gap), Top + (N / Columns) * (Width * 9 / 16 + Gap)) : FVector2D(Gap + (N - Beside) * (RowWide + Gap), RowTop);
			const FBox2D Box(At, At + (bBeside ? FVector2D(Width, Width * 9 / 16) : FVector2D(RowWide, RowTall)));
			DrawPane(Panes[I], Box, false);
			Spots.Add({ Box, Panes[I].Id });
			++N;
		}
	}
	const AViewer* Viewer = Cast<AViewer>(GetOwningPawn());
	const FString Line = Viewer ? Viewer->Help(AreShown()) : FString();
	if (!Line.IsEmpty())
	{
		float Long = 0, High = 0;
		GetTextSize(Line, Long, High, GEngine->GetMediumFont());
		const float X = (Wide - Long) / 2, Y = Tall - High - (AreShown() ? 84 : 18);
		DrawRect(FLinearColor(0.01f, 0.03f, 0.05f, 0.65f), X - 12, Y - 5, Long + 24, High + 10);
		Words(Line, X, Y, FLinearColor::White);
	}
}
