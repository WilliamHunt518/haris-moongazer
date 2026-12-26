#include "Panels.h"

#include "CanvasItem.h"
#include "Companion.h"
#include "Engine/Canvas.h"
#include "Engine/Engine.h"
#include "Engine/Texture2D.h"
#include "Engine/TextureRenderTarget2D.h"
#include "EngineUtils.h"
#include "GameFramework/PlayerController.h"
#include "Flying.h"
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
	bWanted = FParse::Param(FCommandLine::Get(), TEXT("Panels")) || !FParse::Param(FCommandLine::Get(), TEXT("Free")) && !FParse::Value(FCommandLine::Get(), TEXT("Follow="), Any) && !FParse::Value(FCommandLine::Get(), TEXT("View="), Any)
		&& !FParse::Value(FCommandLine::Get(), TEXT("Film="), Any);
	FParse::Value(FCommandLine::Get(), TEXT("Shots="), Shots);
	FString Play;
	FParse::Value(FCommandLine::Get(), TEXT("Fingers="), Play, false);
	TArray<FString> Each;
	Play.ParseIntoArray(Each, TEXT(","));
	for (const FString& One : Each)
	{
		TArray<FString> Of;
		if (One.ParseIntoArray(Of, TEXT(":")) >= 3)
		{
			FFinger& Finger = Fingers.AddDefaulted_GetRef();
			Finger.From = FCString::Atod(*Of[0]);
			Finger.Key = FKey(*Of[1]);
			Finger.To = Finger.From + FCString::Atod(*Of[2]);
			Finger.Much = Of.Num() > 3 ? FCString::Atod(*Of[3]) : 1;
			FString Left, Right;
			if (Of[1].Split(TEXT("/"), &Left, &Right))
			{
				Finger.At = FVector2D(FCString::Atod(*Left), FCString::Atod(*Right));
			}
		}
	}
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
	PlayFingers(*Player);
	if (Companion && !Flying)
	{
		Flying = MakeShared<FFlying>(Companion);
	}
	const bool bWasFlying = Flying && Flying->IsFlying();
	if (Player->WasInputKeyJustPressed(EKeys::V))
	{
		bWanted = !bWanted;
	}
	FVector2D Mouse;
	if (AreShown() && Player->WasInputKeyJustPressed(EKeys::LeftMouseButton) && FindMouse(*Player, Mouse))
	{
		for (const auto& [At, Id] : Spots)
		{
			if (At.IsInside(Mouse))
			{
				Chosen = Id;
				Picked.Empty();
			}
		}
		double Nearest = 25; // pixels
		for (const auto& [At, Id] : Dots)
		{
			if (FVector2D::Distance(At, Mouse) < Nearest)
			{
				Nearest = FVector2D::Distance(At, Mouse);
				Picked = Id;
			}
		}
	}
	if (Flying)
	{
		const AViewer* Viewer = Cast<AViewer>(GetOwningPawn());
		const FString Which = AreShown() ? (Picked.IsEmpty() ? Showing : Picked) : Viewer ? Viewer->Followed() : FString();
		// F climbs down while one flies, and in the free view it stops following
		if (Player->WasInputKeyJustPressed(EKeys::Enter) || Player->WasInputKeyJustPressed(EKeys::Gamepad_Special_Right) || (Player->WasInputKeyJustPressed(EKeys::F) && AreShown() && !Flying->IsFlying()))
		{
			Flying->Take(Which);
		}
		FVector2D Over;
		Flying->Tick(*Player, AreShown() && bWasFlying, FindMouse(*Player, Over) && Here.bIsValid && Here.IsInside(Over));
		if (Flying->Id() != Flew)
		{
			Flew = Flying->Id();
			Chosen.Empty(); // the pilot's picture becomes the large one
			Picked.Empty();
			bWanted |= !Flew.IsEmpty();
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

void APanels::PlayFingers(APlayerController& Player)
{
	if (Fingers.IsEmpty() || !Companion || Companion->Everybody().IsEmpty())
	{
		return;
	}
	const double Now = FPlatformTime::Seconds();
	FingersFrom = FingersFrom > 0 ? FingersFrom : Now;
	for (FFinger& One : Fingers)
	{
		// Also when a slow frame was longer than the whole press
		const bool bDown = Now - FingersFrom >= One.From && (Now - FingersFrom < One.To || (!One.bDown && !One.bDone));
		One.bDone |= bDown;
		if (One.At.X >= 0)
		{
			Pointer = Now - FingersFrom >= One.From ? One.At : Pointer;
			continue;
		}
		if (One.Key.IsAxis1D() && (bDown || One.bDown))
		{
			One.bDown = bDown;
			Player.InputKey(FInputKeyEventArgs::CreateSimulated(One.Key, IE_Axis, bDown ? One.Much : 0, 1, INPUTDEVICEID_NONE, false, Player.GetLocalPlayer() ? Player.GetLocalPlayer()->ViewportClient->Viewport : nullptr));
			continue;
		}
		if (bDown != One.bDown)
		{
			One.bDown = bDown;
			if (bDown && One.Key == EKeys::E)
			{
				Pressed = Now;
				bBefore = false;
			}
			UE_LOG(LogTemp, Display, TEXT("Finger %s %s at %lld"), *One.Key.ToString(), bDown ? TEXT("down") : TEXT("up"), static_cast<int64>((FDateTime::UtcNow() - FDateTime(1970, 1, 1)).GetTotalMilliseconds()));
			Player.InputKey(FInputKeyEventArgs::CreateSimulated(One.Key, bDown ? IE_Pressed : IE_Released, bDown ? 1.f : 0.f));
		}
	}
}

bool APanels::FindMouse(const APlayerController& Player, FVector2D& At) const
{
	if (Pointer.X >= 0)
	{
		int32 Wide = 0, Tall = 0;
		Player.GetViewportSize(Wide, Tall);
		At = Pointer * FVector2D(Wide, Tall);
		return true;
	}
	return Player.GetMousePosition(At.X, At.Y);
}

void APanels::DrawNote(const TArray<FString>& Lines, double X, double Y, const FLinearColor& Colour, float Scale)
{
	for (const FString& Line : Lines)
	{
		float Long = 0, High = 0;
		GetTextSize(Line, Long, High, GEngine->GetMediumFont(), Scale);
		DrawRect(FLinearColor(0.01f, 0.03f, 0.05f, 0.7f), X - Long / 2 - 12, Y - 4, Long + 24, High + 8);
		Words(Line, X - Long / 2, Y, Colour, Scale);
		Y += High + 8;
	}
}

void APanels::DrawHeadUp(const FBox2D& At, const FPane& Pane)
{
	const FFlying::FReply& Is = Flying->Reply();
	const bool bCockpit = Pane.View == EView::Cockpit;
	if ((!bCockpit && Pane.View != EView::Nose) || (bCockpit && Is.Aircraft == TEXT("jet"))) // which has a glass of its own
	{
		return;
	}
	const FLinearColor Green(0.2f, 1, 0.45f, 1), Edge(0, 0.03f, 0.02f, 0.6f);
	const double Unit = At.GetSize().X / 1000; // the page's drawing is 1000 wide too
	const FVector2D Middle = At.GetCenter();
	const auto Line = [&](const FVector2D& A, const FVector2D& B, double Thick)
	{
		if (At.IsInside(A) && At.IsInside(B))
		{
			DrawLine(A.X, A.Y, B.X, B.Y, Edge, Thick + 2); // or it is lost in a pale sky
			DrawLine(A.X, A.Y, B.X, B.Y, Green, Thick);
		}
	};
	const auto Centred = [&](const FString& Text, double X, double Y, float Scale)
	{
		float Long = 0, High = 0;
		GetTextSize(Text, Long, High, GEngine->GetMediumFont(), Scale);
		Words(Text, X - Long / 2 + 1, Y - High / 2 + 1, Edge, Scale);
		Words(Text, X - Long / 2, Y - High / 2, Green, Scale);
	};
	// The way the vehicle points, also while one looks to the side
	const TObjectPtr<AVehicle>* Vehicle = Companion->Everybody().Find(Pane.Agent);
	const double Heading = Vehicle ? FRotator::ClampAxis((*Vehicle)->GetActorRotation().Yaw + 90) : Is.Heading, Tape = At.Min.Y + 122 * Unit;
	for (int32 Mark = FMath::CeilToInt32((Heading - 45) / 10) * 10; Mark <= Heading + 45; Mark += 10)
	{
		const double X = Middle.X + (Mark - Heading) * 4 * Unit;
		const int32 Name = (Mark % 360 + 360) % 360;
		Line(FVector2D(X, Tape - (Name % 30 == 0 ? 12 : 6) * Unit), FVector2D(X, Tape), 1.5);
		if (Name % 30 == 0)
		{
			Centred(Name % 90 == 0 ? FString::Chr(TEXT("NESW")[Name / 90]) : FString::FromInt(Name), X, Tape - 24 * Unit, 1);
		}
	}
	Line(FVector2D(Middle.X, Tape + 4 * Unit), FVector2D(Middle.X - 6 * Unit, Tape + 13 * Unit), 1.5);
	Line(FVector2D(Middle.X, Tape + 4 * Unit), FVector2D(Middle.X + 6 * Unit, Tape + 13 * Unit), 1.5);
	// The horizon, that goes with the camera
	const double Above = 500 * Unit * FMath::Tan(FMath::DegreesToRadians(FMath::Clamp(Pane.Way.GetNormalized().Pitch, -80.0, 80.0))) / FMath::Tan(FMath::DegreesToRadians(Pane.Field / 2.0));
	const double Roll = FMath::DegreesToRadians(-Pane.Way.Roll);
	const auto Tipped = [&](double X, double Y) { return Middle + FVector2D(X * FMath::Cos(Roll) - Y * FMath::Sin(Roll), X * FMath::Sin(Roll) + Y * FMath::Cos(Roll)); };
	for (const double Side : { -1.0, 1.0 })
	{
		Line(Tipped(Side * 215 * Unit, Above), Tipped(Side * 400 * Unit, Above), 2);
		Line(Middle + FVector2D(Side * 10 * Unit, 0), Middle + FVector2D(Side * 30 * Unit, 0), 1.5);
	}
	Line(Middle + FVector2D(0, -18 * Unit), Middle + FVector2D(0, -10 * Unit), 1.5);
	if (bCockpit && !Is.Aircraft.IsEmpty() && Is.Aircraft != TEXT("drone")) // its panel has them
	{
		return;
	}
	for (const auto& [X, Name, Value] : { MakeTuple(-162.0, TEXT("m/s"), FString::Printf(TEXT("%.1f"), Is.Speed)), MakeTuple(162.0, TEXT("m high"), FString::Printf(TEXT("%.0f"), Is.Height)) })
	{
		DrawRect(FLinearColor(0, 0.03f, 0.02f, 0.45f), Middle.X + (X - 48) * Unit, Middle.Y - 19 * Unit, 96 * Unit, 38 * Unit);
		Centred(Value, Middle.X + X * Unit, Middle.Y, 1.6f);
		Centred(Name, Middle.X + X * Unit, Middle.Y - 30 * Unit, 0.9f);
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
		Dots.Add({ Spot, Id });
		if (Id == Picked)
		{
			DrawRect(FLinearColor::White, Spot.X - 14, Spot.Y + 13, 28, 2);
		}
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
		Figures.Add({ TEXT("SPEED"), FString::Printf(TEXT("%.1f m/s"), (*Vehicle)->Fast()) });
		Figures.Add({ TEXT("HEIGHT"), FString::Printf(TEXT("%.0f m"), FMath::Max(0.0, Height)) });
		Figures.Add({ TEXT("HEADING"), FString::Printf(TEXT("%03d"), static_cast<int32>(FMath::RoundToInt(FRotator::ClampAxis((*Vehicle)->GetActorRotation().Yaw + 90)) % 360)) });
	}
	if (Flying && Flying->IsFlying() && Of == Flying->Id() && Figures.Num() == 4) // fresher than what comes for all of them
	{
		const FFlying::FReply& Is = Flying->Reply();
		Figures[1].Value = FString::Printf(TEXT("%.1f m/s"), Is.Speed);
		Figures[2].Value = FString::Printf(TEXT("%.0f m"), Is.Height);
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
	Dots.Reset();
	Here.Init();
	Showing.Empty();
	const bool bFlying = Flying && Flying->IsFlying();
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
			Here = At;
			if (bFlying && Panes[Large].Agent == Flying->Id())
			{
				DrawHeadUp(At, Panes[Large]);
				if (Pressed > 0)
				{
					Before = bBefore ? Before : Panes[Large].Way;
					bBefore = true;
					const FRotator Turned = (Panes[Large].Way - Before).GetNormalized();
					if (FMath::Max(FMath::Abs(Turned.Yaw), FMath::Abs(Turned.Roll)) > 0.3)
					{
						UE_LOG(LogTemp, Display, TEXT("The picture turned %.0f ms after the key"), (FPlatformTime::Seconds() - Pressed) * 1000);
						Pressed = 0;
					}
				}
			}
			DrawFigures(FBox2D(FVector2D(Gap, At.Max.Y + Gap), FVector2D(Wide - Side - 2 * Gap, At.Max.Y + Gap + Below)), Panes[Large]);
			Low = At.Max.Y + Gap + Below;
			Marked = Panes[Large].Agent == TEXT("HUB") ? Companion->AimedAt() : Panes[Large].Agent;
			Showing = Marked;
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
	const FString Line = Viewer && !(bFlying && AreShown()) ? Viewer->Help(AreShown()) : FString();
	if (AreShown() && Here.bIsValid)
	{
		const double Middle = Here.GetCenter().X;
		if (bFlying)
		{
			DrawNote({ Flying->Banner() }, Middle, Here.Min.Y + 8, Flying->IsLost() ? Amber : FLinearColor::White, 1.4f);
			const bool bAll = Viewer && Viewer->IsHelping();
			DrawNote(bAll ? Flying->Help() : TArray<FString>{ TEXT("Esc hands it back   |   H for the keys") }, Middle, Here.Max.Y - (bAll ? 56 : 30), Pale, bAll ? 0.85f : 0.9f);
		}
		else if (!Picked.IsEmpty())
		{
			DrawNote({ TEXT("F or Enter to fly ") + Picked }, Middle, Here.Min.Y + 8, FLinearColor::White, 1.2f);
		}
	}
	if (Flying && !Flying->Note().IsEmpty())
	{
		DrawNote({ Flying->Note() }, Here.bIsValid ? Here.GetCenter().X : Wide / 2, Here.bIsValid ? Here.Max.Y - 96 : Tall / 2, FLinearColor::White, 1.1f);
	}
	if (!Line.IsEmpty())
	{
		float Long = 0, High = 0;
		GetTextSize(Line, Long, High, GEngine->GetMediumFont());
		const float X = (Wide - Long) / 2, Y = Tall - High - (AreShown() ? 84 : 18);
		DrawRect(FLinearColor(0.01f, 0.03f, 0.05f, 0.65f), X - 12, Y - 5, Long + 24, High + 10);
		Words(Line, X, Y, FLinearColor::White);
	}
}
